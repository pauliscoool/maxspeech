package com.maxspeech.android.pipeline

/**
 * Spoken numbers to digits: "in one hour" -> "in 1 hour", "thirty minutes" -> "30 minutes".
 * Mirrors desktop `src-tauri/src/pipeline/numbers.rs`; keep both and their tests identical.
 * A bare small number ("one of them") and anything before a magnitude word ("one billion")
 * stays as spoken words.
 */
object SpokenNumbers {
    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
        "nineteen",
    )
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val MAGNITUDES = setOf("thousand", "million", "billion", "trillion", "thousands", "millions")
    private val UNITS = setOf(
        "hour", "hours", "hr", "hrs", "minute", "minutes", "min", "mins", "second", "seconds", "sec",
        "secs", "day", "days", "week", "weeks", "month", "months", "year", "years", "percent",
        "dollar", "dollars", "buck", "bucks", "cent", "cents", "euro", "euros", "mile", "miles",
        "km", "kilometer", "kilometers", "meter", "meters", "feet", "inches", "pounds", "kg", "am",
        "pm", "oclock", "degrees",
    )
    // "one day I'll ..." is a story opener, not a count: only a lead-in like "in" makes it a count.
    private val SOFT_UNITS = setOf("day", "week", "month", "year", "days", "weeks", "months", "years")
    private val COUNT_LEAD = setOf("in", "for", "within", "after", "about", "over", "than", "past")

    /** Time units whose digits must never be spelled back into words. */
    val TIME_UNITS = setOf(
        "hour", "hours", "hr", "hrs", "minute", "minutes", "min", "mins", "second", "seconds", "sec", "secs",
    )

    private data class Core(val lead: String, val core: String, val trail: String)

    private fun core(word: String): Core {
        val start = word.indexOfFirst { it.isLetterOrDigit() }.let { if (it < 0) word.length else it }
        val rest = word.substring(start)
        val end = rest.indexOfLast { it.isLetterOrDigit() }.let { if (it < 0) 0 else it + 1 }
        return Core(word.substring(0, start), rest.substring(0, end), rest.substring(end))
    }

    private fun ones(p: String): Int? = ONES.indexOf(p).takeIf { it >= 0 }

    private fun tens(p: String): Int? = TENS.indexOf(p).takeIf { it >= 0 }?.let { (it + 2) * 10 }

    private fun value(parts: List<String>): Int? {
        var i = 0
        var v = 0
        val first = parts.firstOrNull()?.let(::ones)
        if (first != null && first in 1..9 && parts.getOrNull(1) == "hundred") {
            v = first * 100
            i = 2
        }
        parts.getOrNull(i)?.let { p ->
            val n = ones(p)
            val t = tens(p)
            if (n != null) {
                v += n
                i++
            } else if (t != null) {
                v += t
                i++
                val tail = parts.getOrNull(i)?.let(::ones)
                if (tail != null && tail in 1..9) {
                    v += tail
                    i++
                }
            }
        }
        return if (i == parts.size && i > 0) v else null
    }

    private fun partsOf(core: String): List<String>? {
        val parts = core.lowercase().split('-')
        return parts.takeIf { l -> l.all { it == "hundred" || ones(it) != null || tens(it) != null } }
    }

    private fun bare(word: String): String = core(word).core.filter { it.isLetterOrDigit() }.lowercase()

    fun digits(text: String): String = text.split('\n').joinToString("\n", transform = ::digitsLine)

    private fun digitsLine(text: String): String {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            var found: Pair<Int, Int>? = null
            val flat = ArrayList<String>()
            for (n in 0 until minOf(6, words.size - i)) {
                val c = core(words[i + n])
                // Quotes/brackets or inner punctuation end a number phrase.
                val parts = partsOf(c.core)?.takeIf { n == 0 || c.lead.isEmpty() } ?: break
                flat.addAll(parts)
                value(flat)?.let { found = it to (n + 1) }
                if (c.trail.isNotEmpty()) break
            }
            val hit = found
            if (hit == null) {
                out.add(words[i])
                i++
                continue
            }
            val (v, n) = hit
            val last = core(words[i + n - 1])
            val endsClean = last.trail.isEmpty()
            val next = words.getOrNull(i + n)?.let(::bare).orEmpty()
            val prev = out.lastOrNull()?.let(::bare).orEmpty()
            val counted = endsClean && next in UNITS &&
                !(v == 1 && next in SOFT_UNITS && prev !in COUNT_LEAD)
            val big = endsClean && next in MAGNITUDES
            if (big || !(counted || v >= 21)) {
                out.add(words[i])
                i++
                continue
            }
            out.add("${core(words[i]).lead}$v${last.trail}")
            i += n
        }
        return out.joinToString(" ")
    }
}
