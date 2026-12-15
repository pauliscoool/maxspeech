package com.maxspeech.android.pipeline

/**
 * Spoken lists ("step one… step two…", "first… second…", "bullet point…", "I need eggs, milk and
 * bread") to one item per line. Desktop `src-tauri/src/pipeline/lists.rs` is the same code in
 * Rust; both must pass `shared/dictation/lists_golden.json`.
 */
object ListFormatter {
    private enum class Kind { Step, Number, Bullet, Ordinal, Digit, Cardinal }

    private class Word(val text: String, val at: Int) {
        val bare = text.filter { it.isLetterOrDigit() }.lowercase()
        val hasPause = text.last() in ",.;:!?"

        // "p.m." and "J." do not end a sentence.
        val endsSentence = text.last() in "!?" ||
            (text.endsWith('.') && '.' !in text.dropLast(1) && (text.length > 2 || text[0] in '0'..'9'))
    }

    private class Marker(val at: Int, val content: Int, val paused: Boolean, val last: Boolean)

    private val CARDINALS = listOf(
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    )
    private val ORDINALS = listOf(
        "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth",
    )

    /** "the first", "between step one": the marker belongs to a sentence, it does not start an item. */
    private val NOT_BEFORE = setOf(
        "a", "an", "the", "this", "that", "my", "your", "his", "her", "our", "their", "its", "every",
        "each", "in", "on", "at", "to", "for", "from", "of", "by", "with", "after", "before",
        "between", "until", "is", "was", "are", "no", "not", "into", "about", "than", "other", "one",
    )

    /** "step one is done", "first place": same, seen from the word after. */
    private val NOT_AFTER = setOf(
        "is", "was", "are", "were", "isnt", "wasnt", "of", "has", "had", "will", "would", "should",
        "took", "takes", "went", "goes", "points",
    )
    private val NOT_AFTER_ORDINAL = setOf(
        "place", "time", "week", "day", "month", "year", "one", "ones", "name", "thing", "person",
        "part", "half", "floor", "grade", "class", "try", "round", "quarter", "step",
    )

    /** An enumerated thing never starts like this; a clause does. */
    private val NOT_ITEM_START = setOf(
        "to", "i", "im", "you", "we", "he", "she", "they", "it", "its", "that", "this", "which",
        "but", "so", "because", "if", "when", "then", "not", "is", "are", "was", "please",
    )
    private val INTRO_FILLERS = setOf("ok", "okay", "so", "alright", "well", "and", "then", "um", "uh")
    private val BULLET_COMMANDS = setOf("bullet points", "bullets", "bullet list", "bulleted list")
    private val SPACE = Regex("\\S+")
    private val NUMBERED_LINE = Regex("""^\s*[0-9]+\. """)
    private val LIST_LINE = Regex("""^\s*(?:[-•]|[0-9]+\.) """)

    fun format(text: String): String {
        if (text.lines().count { LIST_LINE.containsMatchIn(it) } >= 2) return text
        val words = SPACE.findAll(text).map { Word(it.value, it.range.first) }.toList()
        return markedList(text, words) ?: plainEnumeration(text, words) ?: text
    }

    /** False when the AI split or merged spoken steps, which shifts every number after it. */
    fun keepsNumbering(list: String, reply: String): Boolean {
        val spoken = list.lines().count { NUMBERED_LINE.containsMatchIn(it) }
        return spoken == 0 || spoken == reply.lines().count { NUMBERED_LINE.containsMatchIn(it) }
    }

    private fun isNumber(word: Word?, n: Int) =
        word != null && (word.bare == n.toString() || word.bare == CARDINALS.getOrNull(n - 1))

    /** The [n]th marker of this kind at word [i], if there is one. */
    private fun markerAt(kind: Kind, words: List<Word>, i: Int, n: Int): Marker? {
        val prev = words.getOrNull(i - 1)
        val boundary = prev == null || prev.hasPause || prev.bare in setOf("and", "then", "so", "next")
        if (prev != null && !prev.hasPause && prev.bare in NOT_BEFORE) return null
        fun bare(k: Int) = words.getOrNull(k)?.bare.orEmpty()
        val word = words[i]
        var last = false
        var content = when (kind) {
            Kind.Step -> {
                val k = if (bare(i + 1) == "number") i + 2 else i + 1
                if (word.bare != "step" || !isNumber(words.getOrNull(k), n)) return null
                k + 1
            }
            Kind.Number -> {
                if (word.bare != "number" || !isNumber(words.getOrNull(i + 1), n)) return null
                i + 2
            }
            Kind.Bullet -> when {
                word.bare != "bullet" -> return null
                bare(i + 1) == "point" -> i + 2
                boundary -> i + 1
                else -> return null
            }
            Kind.Ordinal -> {
                val nth = ORDINALS.getOrNull(n - 1)?.let { word.bare == it || word.bare == it + "ly" } == true
                last = n > 2 && boundary && (word.bare == "lastly" || word.bare == "finally")
                when {
                    !nth && !last -> return null
                    n == 1 && bare(i + 1) == "of" && bare(i + 2) == "all" -> i + 3
                    n == 1 && bare(i + 1) == "off" -> i + 2
                    else -> i + 1
                }
            }
            Kind.Digit -> if (word.text == "$n." || word.text == "$n)") i + 1 else return null
            Kind.Cardinal ->
                if (boundary && word.hasPause && word.bare == CARDINALS.getOrNull(n - 1)) i + 1 else return null
        }
        val paused = words.getOrNull(content - 1)?.hasPause == true
        if (!paused) {
            if (bare(content) == "is" && bare(content + 1) == "to") {
                content += 2
            } else if (bare(content) in NOT_AFTER || (kind == Kind.Ordinal && bare(content) in NOT_AFTER_ORDINAL)) {
                return null
            }
        } else if (kind == Kind.Ordinal && n > 1 && !boundary && !words[content - 1].text.endsWith(',')) {
            // "She came second. It was fun."
            return null
        }
        // "my passport second, the charger": a lost pause, trusted only as one of three.
        return Marker(i, content, paused && (boundary || n == 1), last)
    }

    private fun findMarkers(kind: Kind, words: List<Word>): List<Marker> {
        val markers = ArrayList<Marker>()
        var i = 0
        while (i < words.size) {
            val m = markerAt(kind, words, i, markers.size + 1)
            if (m == null) {
                i++
                continue
            }
            markers.add(m)
            if (m.last) break
            i = m.content
        }
        val enough = when (kind) {
            Kind.Step, Kind.Number, Kind.Bullet -> 2
            Kind.Ordinal -> if (markers.all { it.paused }) 2 else 3
            Kind.Digit -> if (markers.firstOrNull()?.at == 0) 2 else 3
            Kind.Cardinal -> 3
        }
        return if (markers.size < enough) emptyList() else markers
    }

    /** Drop what only connects items: "and then" around it and "go ahead and" in front. */
    private fun trimItem(item: List<Word>): List<Word> {
        var words = item
        while (words.isNotEmpty()) {
            val last = words.last()
            if (last.text.last() in ".!?") break
            val before = words.getOrNull(words.size - 2)
            val connects = last.bare == "and" || last.bare == "then" ||
                // "open the next" keeps its word; a connector follows a finished item.
                (last.bare in setOf("next", "new", "another") &&
                    before != null && (before.hasPause || before.bare == "and" || before.bare == "then"))
            if (!connects) break
            words = words.dropLast(1)
        }
        while (true) {
            words = when {
                words.size > 1 && (words[0].bare == "and" || words[0].bare == "then") -> words.drop(1)
                words.size > 3 && words[0].bare == "go" && words[1].bare == "ahead" && words[2].bare == "and" ->
                    words.drop(3)
                else -> return words
            }
        }
    }

    private fun capitalize(text: String): String {
        // "iPhone" and "eBay" keep their own casing.
        val firstWord = text.substringBefore(' ')
        return if (firstWord.drop(1).any { it.isUpperCase() }) text else text.replaceFirstChar { it.uppercase() }
    }

    private fun introLine(text: String): String {
        val words = SPACE.findAll(text).map { Word(it.value, it.range.first) }.toMutableList()
        if (words.all { it.bare in INTRO_FILLERS }) return ""
        if (text.endsWith("\n\n")) return text.trimEnd() + "\n\n"
        var end = text.trimEnd()
        while (words.isNotEmpty() && words.last().bare in setOf("and", "then", "so") && words.last().text.last() !in ".!?") {
            end = end.substring(0, words.removeAt(words.lastIndex).at).trimEnd()
        }
        if (words.joinToString(" ") { it.bare } in BULLET_COMMANDS) return ""
        if (end.last() in "!?") return "$end\n"
        return end.trimEnd(',', '.', ';', ':', ' ') + ":\n"
    }

    private fun render(intro: String, items: List<List<Word>>, outro: String, numbered: Boolean): String {
        val sentences = items.any { item -> item.dropLast(1).any { it.endsSentence } } ||
            (items.any { it.size >= 4 } && items.any { it.last().text.endsWith('.') })
        val lines = items.mapIndexed { n, item ->
            var line = capitalize(item.joinToString(" ") { it.text }.trimEnd(',', ';', ':'))
            if (line.endsWith('.') && item.last().endsSentence) line = line.dropLast(1)
            if (sentences && line.last() !in ".!?") line += "."
            if (numbered) "${n + 1}. $line" else "- $line"
        }
        val tail = outro.trim()
        return introLine(intro) + lines.joinToString("\n") + if (tail.isEmpty()) "" else "\n\n$tail"
    }

    private fun from(text: String, words: List<Word>, k: Int) = words.getOrNull(k)?.let { text.substring(it.at) }.orEmpty()

    private fun markedList(text: String, words: List<Word>): String? =
        Kind.entries.firstNotNullOfOrNull { kind -> markedList(kind, text, words) }

    private fun markedList(kind: Kind, text: String, words: List<Word>): String? {
        val markers = findMarkers(kind, words)
        val last = markers.lastOrNull() ?: return null
        // Same word after every ordinal: "first week, second week, third week".
        if (kind == Kind.Ordinal && markers.none { it.paused } &&
            markers.map { words.getOrNull(it.content)?.bare }.distinct().size == 1
        ) {
            return null
        }
        // The last item stops at a blank line.
        var end = (last.content + 1 until words.size)
            .firstOrNull { "\n\n" in text.substring(words[it - 1].at, words[it].at) } ?: words.size
        fun range(n: Int): List<Word> {
            val stop = markers.getOrNull(n + 1)?.at ?: end
            return if (markers[n].content < stop) words.subList(markers[n].content, stop) else emptyList()
        }
        // One sentence per item until the last: whatever follows its first sentence is not the list.
        if ((0 until markers.lastIndex).all { n -> trimItem(range(n)).dropLast(1).none { it.endsSentence } }) {
            end = (last.content until end).firstOrNull { words[it].endsSentence }?.plus(1) ?: end
        }
        val items = markers.indices.map { trimItem(range(it)) }
        if (items.any { item -> item.all { it.bare.isEmpty() } }) return null
        // "Do step one first and step two later."
        if (kind == Kind.Step && items.size == 2 && items.all { it.size == 1 }) return null
        return render(text.substring(0, words[markers[0].at].at), items, from(text, words, end), kind != Kind.Bullet)
    }

    private fun plainEnumeration(text: String, words: List<Word>): String? =
        words.indices.firstNotNullOfOrNull { plainEnumeration(text, words, it) }

    /** An enumeration that was clearly announced before word [i] + 1: "I need …", "shopping list, …", "…: …". */
    private fun plainEnumeration(text: String, words: List<Word>, i: Int): String? {
        val cue = words[i]
        val prev = words.getOrNull(i - 1)?.bare.orEmpty()
        val titled = cue.text.endsWith(':') || (
            cue.text.last() in ",." &&
                (cue.bare in setOf("list", "following", "bullets") || (cue.bare == "points" && prev == "bullet"))
            )
        val verb = !cue.hasPause && (cue.bare in setOf("need", "buy", "pack") || (cue.bare == "up" && prev == "pick"))
        if (!titled && !verb) return null

        val start = i + 1
        val end = (start until words.size).firstOrNull { words[it].endsSentence }?.plus(1) ?: words.size
        val items = ArrayList<List<Word>>()
        var item = ArrayList<Word>()
        for (word in words.subList(start, end)) {
            item.add(word)
            if (word.text.endsWith(',')) {
                items.add(item)
                item = ArrayList()
            }
        }
        if (item.isNotEmpty()) items.add(item)
        val tail = items.removeLastOrNull() ?: return null
        val and = tail.indexOfLast { it.bare == "and" || it.bare == "or" }
        if (and > 0) items.add(tail.subList(0, and))
        items.add(tail.drop(and + 1))
        val ok = items.size >= 3 && (and >= 0 || titled) &&
            items.all { it.size in 1..4 && it[0].bare !in NOT_ITEM_START }
        if (!ok) return null
        return render(text.substring(0, words[start].at), items, from(text, words, end), numbered = false)
    }
}
