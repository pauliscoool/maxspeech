package com.maxspeech.android.pipeline

/** Port of desktop `pipeline/commands.rs` — keep phrases identical. */
object VoiceCommands {

    sealed class Result {
        object ScratchThat : Result()
        data class Rewrite(val instruction: String) : Result()
        data class InsertText(val text: String) : Result()
    }

    private val SCRATCH = setOf("scratch that", "undo that", "delete that", "never mind")
    private val INSERTS = mapOf(
        "new line" to "\n", "newline" to "\n", "new paragraph" to "\n\n",
        "period" to ".", "full stop" to ".", "comma" to ",", "question mark" to "?",
        "exclamation mark" to "!", "exclamation point" to "!",
    )
    // "make it work" / "make this a priority" are dictation, not rewrite consent: a long dictation
    // starting that way used to replace the last paste and vanish from History (desktop parity).
    private val REWRITE_PREFIXES = listOf("rewrite as ")
    /** A real rewrite instruction is short; anything longer is someone talking. */
    private const val MAX_REWRITE_WORDS = 12

    /** Whole-utterance transforms (desktop `TRANSFORMS` parity); a longer sentence stays dictation. */
    private val TRANSFORMS = setOf(
        "make it formal", "make it shorter", "make it casual", "make it longer",
        "make it clearer", "make it more polite", "make it more direct", "make it more confident",
        "bullet that", "fix grammar", "summarize that", "make it an email",
        "all caps", "all lowercase",
    )
    private const val MAX_TRANSLATE_TARGET_WORDS = 3

    fun check(text: String): Result? {
        val t = text.lowercase().trim().trimEnd('.')
        if (t in SCRATCH) return Result.ScratchThat
        INSERTS[t]?.let { return Result.InsertText(it) }
        val phrase = t.trimEnd('.', '!', '?', ',').trim()
        if (phrase in TRANSFORMS) return Result.Rewrite(phrase)
        if (phrase.startsWith("translate to ")) {
            val n = phrase.removePrefix("translate to ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
            if (n in 1..MAX_TRANSLATE_TARGET_WORDS) return Result.Rewrite(phrase)
        }
        for (p in REWRITE_PREFIXES) {
            val instruction = t.removePrefix(p)
            if (t.startsWith(p) && instruction.isNotBlank() &&
                instruction.trim().split(Regex("\\s+")).size <= MAX_REWRITE_WORDS
            ) {
                return Result.Rewrite(instruction)
            }
        }
        return null
    }
}
