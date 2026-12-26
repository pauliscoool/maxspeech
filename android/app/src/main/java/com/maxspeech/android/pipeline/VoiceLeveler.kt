package com.maxspeech.android.pipeline

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tanh

/**
 * One steady voice level however far the speaker is from the mic: for the cloud models, the
 * recording, the bars and every "did anyone speak" check. The on-device model gets the same
 * stretch of the untouched mic: it evens out loudness itself, and any gain cost it words.
 * Tracks the room's noise floor and the voice's level, and holds the voice at [TARGET_DB].
 * Nothing is ever muted: between phrases the gain only steps back, so soft words survive.
 * Same rules as desktop `leveler.rs`: change both.
 *
 * [lastRoomDb]: what [roomDb] said after the last take, null if there was none.
 */
class VoiceLeveler(private val lastRoomDb: Float? = null) {
    private var speechDb = START_DB
    private var power = 0f
    private val recent = FloatArray(FLOOR_FRAMES)
    private var frames = 0
    private var noiseDb = Float.MAX_VALUE
    /** The last frame had sound in it, however quiet. */
    private var live = false
    private var hang = 0
    private var heard = false
    private var gainDb = TARGET_DB - START_DB + PAUSE_DB
    private var pending = ShortArray(0)

    /** The room's noise, once enough of this take was heard to know it. */
    val roomDb: Float? get() = noiseDb.takeIf { frames >= ROOM_KNOWN_FRAMES }

    /** Level 16 kHz audio. Up to 10 ms is held back until the next call. */
    fun process(input: ShortArray): ShortArray {
        val all = pending + input
        val whole = all.size / FRAME * FRAME
        for (start in 0 until whole step FRAME) levelFrame(all, start)
        pending = all.copyOfRange(whole, all.size)
        return all.copyOf(whole)
    }

    private fun levelFrame(pcm: ShortArray, start: Int) {
        var energy = 0f
        for (i in start until start + FRAME) {
            val x = pcm[i] / 32768f
            energy += x * x
        }
        val now = energy / FRAME
        power = if (frames == 0) now else power + (now - power) * SMOOTH
        val db = toDb(now)
        val smoothDb = toDb(power)

        // The first frame after silence is still partly silent.
        val wasLive = live
        live = db > DIGITAL_SILENCE_DB
        if (live && wasLive) {
            recent[frames++ % FLOOR_FRAMES] = smoothDb
            noiseDb = Float.MAX_VALUE
            for (i in 0 until minOf(frames, FLOOR_FRAMES)) noiseDb = minOf(noiseDb, recent[i])
        }
        val room = if (frames < ROOM_KNOWN_FRAMES) minOf(noiseDb, lastRoomDb ?: ROOM_GUESS_DB) else noiseDb

        val voiced = smoothDb > maxOf(room + ABOVE_NOISE_DB, FAINTEST_VOICE_DB) && db > speechDb - OTHER_VOICE_DB
        if (voiced) {
            hang = HANG_FRAMES
            heard = true
            speechDb += (db - speechDb) * if (db > speechDb) LOUDER else QUIETER
        } else if (hang > 0) {
            hang--
        } else if (speechDb > START_DB) {
            // The speaker may have moved away: let a quieter voice in again.
            speechDb -= PAUSE_FALL_DB
        }

        val from = gainDb
        val gain = (TARGET_DB - speechDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        gainDb = gain
        if (hang == 0) {
            val quiet = minOf(gain + PAUSE_DB, (ROOM_DB - noiseDb).coerceAtLeast(0f))
            val step = if (heard) ((speechDb - noiseDb - NOISY_DB) * 2f).coerceAtLeast(0f) else Float.MAX_VALUE
            gainDb = maxOf(quiet, gain - step)
        }
        for (i in 0 until FRAME) {
            val step = from + (gainDb - from) * (i + 1) / FRAME
            pcm[start + i] = (softLimit(pcm[start + i] / 32768f * 10f.pow(step / 20f)) * 32767f).toInt().toShort()
        }
    }

    private fun toDb(power: Float): Float = 10f * log10(power.coerceAtLeast(1e-10f))

    private fun softLimit(x: Float): Float =
        if (abs(x) <= 0.9f) x else sign(x) * (0.9f + 0.1f * tanh((abs(x) - 0.9f) / 0.1f))

    private companion object {
        /** 10 ms at 16 kHz. */
        const val FRAME = 160
        const val TARGET_DB = -20f
        const val MAX_GAIN_DB = 40f
        const val MIN_GAIN_DB = -12f
        const val PAUSE_DB = -15f
        /** Room noise between phrases is never lifted above this, so a pause stays a pause. */
        const val ROOM_DB = -48f
        /**
         * Each take starts out expecting a far voice: a loud one is caught within a few frames, a
         * quiet one would take a second to climb up to. Lower than this, a rustle in an empty room
         * comes out loud enough for the on-device model to invent words from.
         */
        const val START_DB = -42f
        const val LOUDER = 0.4f
        const val QUIETER = 0.012f
        const val PAUSE_FALL_DB = 0.06f
        /**
         * Speech dips to the room's own level between syllables, so the quietest frame of the last
         * 2 s is the noise floor even while someone talks.
         */
        const val FLOOR_FRAMES = 200
        /**
         * Voice is judged on ~30 ms of sound: single 10 ms frames of fan noise jump about too much
         * to tell from a faint voice.
         */
        const val SMOOTH = 0.35f
        const val ABOVE_NOISE_DB = 7f
        /** A voice this close to the noise is easily missed, so the step back between phrases shrinks. */
        const val NOISY_DB = 10f
        const val FAINTEST_VOICE_DB = -65f
        /** Below one 16-bit step: a driver still waking up or a noise gate, not the sound of the room. */
        const val DIGITAL_SILENCE_DB = -90f
        /**
         * A take can open mid-word, before its room was heard; a far first word then passes for room
         * noise. So the last take's room counts for the first 0.5 s, or this guess if there was none.
         */
        const val ROOM_GUESS_DB = -52f
        const val ROOM_KNOWN_FRAMES = 50
        /** Someone else across the room while the user talks close to the mic. */
        const val OTHER_VOICE_DB = 30f
        /** 350 ms: covers the gaps inside a phrase and its trailing-off end. */
        const val HANG_FRAMES = 35
    }
}
