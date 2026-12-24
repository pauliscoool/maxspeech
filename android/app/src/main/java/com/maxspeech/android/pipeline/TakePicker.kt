package com.maxspeech.android.pipeline

import com.maxspeech.android.data.SttLanguages

/** One recognized word; times are seconds into the recording. [language] is only known in mixed mode. */
data class HeardWord(val text: String, val confidence: Double, val start: Double, val end: Double, val language: String = "")

data class Take(val text: String, val words: List<HeardWord>)

/**
 * With several languages picked, mixed mode hears English about 1.5x worse than the English model
 * ("ball knowledge" came back as "bald knowledge"). So each picked language's own model hears the
 * take too, and mixed mode only wins when two languages were really spoken.
 * Same rule as desktop `stt/pick.rs`; both have the same tests.
 */
object TakePicker {
    /** Most own-language models run beside mixed mode; more would mostly cost upload time. */
    const val MAX_MODELS = 3
    private const val SLACK = 0.15
    private const val MARGIN = 0.05
    private const val MIN_WORDS_RATIO = 0.6
    private const val SAME_WORDS = 0.7
    private const val SURE = 0.7
    /** How much surer than the main language another one must be when mixed mode never heard it. */
    private const val LEAD = 0.1

    /** [own] maps a picked language to what its own model heard. */
    fun pick(mixed: Take, own: Map<String, Take>, picked: List<String>): Take {
        val main = own[picked.firstOrNull()]?.takeIf { covers(mixed.words, it.words) }
        val candidates = own.filter { (lang, take) ->
            take.words.isNotEmpty() && (lang == picked.first() || believable(lang, take, main, mixed, picked))
        }.values
        if (mixed.words.isEmpty()) return candidates.maxByOrNull { mean(it.words) } ?: mixed
        // A word in a script nobody picked means mixed mode was guessing, so it can't win on confidence.
        val stray = mixed.words.any { SttLanguages.strayScript(it.text, picked) }
        if (candidates.any { halfHeard(mixed.words, it.words) }) return mixed
        if (!stray && twoScripts(mixed.words)) return mixed
        val best = candidates.filter { covers(mixed.words, it.words) }.maxByOrNull { mean(it.words) } ?: return mixed
        return if (stray || mean(best.words) >= mean(mixed.words) - MARGIN) best else mixed
    }

    /** A short English take can sound like Russian to the Russian model ("Yeah, for sure" → "Я ФШО"). */
    private fun believable(lang: String, take: Take, main: Take?, mixed: Take, picked: List<String>): Boolean {
        val sameAlphabet = !otherAlphabet(take.words, picked) || otherAlphabet(mixed.words, picked)
        val heardInMixed = mixed.words.any { it.language.substringBefore('-') == lang.substringBefore('-') }
        return sameAlphabet && (heardInMixed || mean(take.words) >= mean(main?.words.orEmpty()) + LEAD)
    }

    /** Has a word in a picked language's own, non-Latin alphabet. */
    private fun otherAlphabet(words: List<HeardWord>, picked: List<String>) =
        words.any { SttLanguages.strayScript(it.text, emptyList()) && !SttLanguages.strayScript(it.text, picked) }

    private fun mean(words: List<HeardWord>) = if (words.isEmpty()) 0.0 else words.sumOf { it.confidence } / words.size

    private fun overlaps(word: HeardWord, others: List<HeardWord>) =
        others.any { it.start < word.end + SLACK && it.end > word.start - SLACK }

    /** Heard something everywhere mixed mode did, so no sentence would go missing. */
    private fun covers(mixed: List<HeardWord>, own: List<HeardWord>) =
        own.size >= mixed.size * MIN_WORDS_RATIO && mixed.all { overlaps(it, own) }

    /** This model agreed on part of the take and stayed silent on the rest: two languages were spoken. */
    private fun halfHeard(mixed: List<HeardWord>, own: List<HeardWord>): Boolean {
        val heard = mixed.filter { overlaps(it, own) }
        if (heard.size < 3 || mixed.size - heard.size < 2) return false
        val ownWords = own.map { plain(it.text) }.toSet()
        return heard.count { plain(it.text) in ownWords } >= heard.size * SAME_WORDS
    }

    /** Latin and another alphabet together, and the rarer one was heard clearly. */
    private fun twoScripts(words: List<HeardWord>): Boolean {
        val (latin, other) = words.filter { w -> w.text.any(Char::isLetter) }
            .partition { w -> Character.UnicodeScript.of(w.text.first(Char::isLetter).code) == Character.UnicodeScript.LATIN }
        val rarer = if (other.size < latin.size) other else latin
        return rarer.isNotEmpty() && mean(rarer) >= SURE
    }

    private fun plain(word: String) = word.lowercase().filter(Char::isLetterOrDigit)
}
