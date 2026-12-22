package com.maxspeech.android.pipeline

/**
 * Spoken numbers to digits: "in one hour" -> "in 1 hour", "thirty minutes" -> "30 minutes".
 * Mirrors desktop `src-tauri/src/pipeline/numbers.rs`; keep both and their tests identical.
 * A bare small number ("one of them") and anything before a magnitude word ("one billion")
 * stays as spoken words. Prices get the sign: "fifteen dollars" -> "$15".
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

    private val DOLLARS = setOf("dollar", "dollars")

    private data class Core(val lead: String, val core: String, val trail: String)

    private fun core(word: String): Core {
        val start = word.indexOfFirst { it.isLetterOrDigit() }.let { if (it < 0) word.length else it }
        val rest = word.substring(start)
        val end = rest.indexOfLast { it.isLetterOrDigit() }.let { if (it < 0) 0 else it + 1 }
        return Core(word.substring(0, start), rest.substring(0, end), rest.substring(end))
    }

    private fun ones(p: String): Int? = ONES.indexOf(p).takeIf { it >= 0 }

    private fun tens(p: String): Int? = TENS.indexOf(p).takeIf { it >= 0 }?.let { (it + 2) * 10 }

    // Ones, or tens with an optional ones: (value, words used).
    private fun small(parts: List<String>): Pair<Int, Int> {
        val p = parts.firstOrNull() ?: return 0 to 0
        ones(p)?.let { return it to 1 }
        val t = tens(p) ?: return 0 to 0
        val tail = parts.getOrNull(1)?.let(::ones)
        return if (tail != null && tail in 1..9) t + tail to 2 else t to 1
    }

    private fun hundreds(parts: List<String>): Int? {
        var (v, i) = small(parts)
        if (v > 0 && parts.getOrNull(i) == "hundred") {
            val (rest, used) = small(parts.drop(i + 1))
            v = v * 100 + rest
            i += 1 + used
        }
        return if (i == parts.size && i > 0) v else null
    }

    private fun value(parts: List<String>): Int? {
        val k = parts.indexOf("thousand")
        if (k < 0) return hundreds(parts)
        val head = hundreds(parts.take(k))?.takeIf { it > 0 } ?: return null
        val tail = if (k + 1 == parts.size) 0 else hundreds(parts.drop(k + 1)) ?: return null
        return head * 1000 + tail
    }

    private fun partsOf(core: String): List<String>? {
        val parts = core.lowercase().split('-')
        return parts.takeIf { l -> l.all { it == "hundred" || it == "thousand" || ones(it) != null || tens(it) != null } }
    }

    private fun bare(word: String): String = core(word).core.filter { it.isLetterOrDigit() }.lowercase()

    // "1500" as written in a price: "1,500".
    private fun grouped(number: String): String =
        if (number.length < 4 || !number.all { it in '0'..'9' }) number
        else number.reversed().chunked(3).joinToString(",").reversed()

    // A plain number with nothing after it: (lead, digits).
    private fun amount(word: String): Pair<String, String>? {
        val c = core(word)
        val ok = c.trail.isEmpty() && '$' !in c.lead && c.core.firstOrNull() in '0'..'9' &&
            c.core.all { it in '0'..'9' || it == ',' || it == '.' }
        return if (ok) c.lead to c.core else null
    }

    /** "15 dollars" -> "$15", "15 dollars and 50 cents" -> "$15.50", "10 to 15 dollars" -> "$10 to $15". */
    private fun prices(words: List<String>): List<String> {
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            val price = amount(words[i])
            val unit = words.getOrNull(i + 1)?.let(::core)
            // Lowercase only: "Dollar Tree" and German "Dollar" are names, not our unit.
            if (price == null || unit == null || unit.lead.isNotEmpty() || unit.core !in DOLLARS) {
                out.add(words[i])
                i++
                continue
            }
            val (lead, number) = price
            var text = "$lead\$${grouped(number)}"
            var trail = unit.trail
            var used = 2
            val at = i + 2 + if (words.getOrNull(i + 2) == "and") 1 else 0
            if (trail.isEmpty() && '.' !in number) {
                val cents = words.getOrNull(at)?.let(::amount)
                val word = words.getOrNull(at + 1)?.let(::core)
                if (cents != null && word != null && cents.first.isEmpty() && cents.second.length <= 2 &&
                    (word.core == "cent" || word.core == "cents")
                ) {
                    text = "$text.${cents.second.padStart(2, '0')}"
                    trail = word.trail
                    used = at + 2 - i
                }
            }
            // The low end of a range: "10 to 15 dollars", "between 5 and 10 dollars".
            val n = out.size
            val link = n >= 2 && (out[n - 1] == "to" || out[n - 1] == "or" ||
                (out[n - 1] == "and" && n >= 3 && bare(out[n - 3]) == "between"))
            if (link) {
                val c = core(out[n - 2])
                val low = amount(out[n - 2])?.second
                    ?: partsOf(c.core)?.takeIf { c.trail.isEmpty() }?.let(::value)?.toString()
                if (low != null) out[n - 2] = "${c.lead}\$${grouped(low)}"
            }
            out.add("$text$trail")
            i += used
        }
        return out
    }

    fun digits(text: String): String = text.split('\n').joinToString("\n", transform = ::digitsLine)

    private fun digitsLine(text: String): String {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            var found: Pair<Int, Int>? = null
            val flat = ArrayList<String>()
            fun after(n: Int) = words.getOrNull(i + n)?.let(::bare).orEmpty()
            // "a hundred dollars": "a" counts as one, but only in a price.
            val article = bare(words[i]) == "a" && (after(1) == "hundred" || after(1) == "thousand")
            for (n in 0 until minOf(12, words.size - i)) {
                val c = core(words[i + n])
                // "two hundred and fifty"
                if (c.core == "and" && c.lead.isEmpty() && c.trail.isEmpty() &&
                    (flat.lastOrNull() == "hundred" || flat.lastOrNull() == "thousand")
                ) continue
                // Quotes/brackets or inner punctuation end a number phrase.
                val raw = if (n == 0 && article) listOf("one") else partsOf(c.core)
                val parts = raw?.takeIf { n == 0 || c.lead.isEmpty() } ?: break
                flat.addAll(parts)
                value(flat)?.let {
                    val next = after(n + 1)
                    // Never cut a number before its "hundred"; thousands become digits only in prices.
                    if (next != "hundred" && (next in DOLLARS || (it < 1000 && !article))) found = it to (n + 1)
                }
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
        return prices(out).joinToString(" ")
    }
}
