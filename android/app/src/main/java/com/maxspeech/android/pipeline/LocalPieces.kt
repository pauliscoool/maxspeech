package com.maxspeech.android.pipeline

/**
 * A local take is decoded in pieces while the user talks, each cut at the quietest moment
 * 8-14 s in (a gap between words). Only the last piece is left after release, and no single
 * decode is long enough to run the phone out of memory. Same rule as desktop `local_stt::next_cut`.
 */
object LocalPieces {
    const val SAMPLE_RATE = 16_000
    const val PIECE_MIN = 8 * SAMPLE_RATE
    const val PIECE_MAX = 14 * SAMPLE_RATE
    private const val QUIET_WINDOW = SAMPLE_RATE / 10

    /** End (in samples) of the next piece starting at sample [from] of 16-bit LE [pcm], or null. */
    fun nextCut(pcm: ByteArray, from: Int): Int? {
        if (pcm.size / 2 < from + PIECE_MAX) return null
        var best = -1
        var bestEnergy = Long.MAX_VALUE
        var start = from + PIECE_MIN
        while (start <= from + PIECE_MAX - QUIET_WINDOW) {
            var energy = 0L
            for (i in start until start + QUIET_WINDOW) {
                val v = ((pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)).toShort().toLong()
                energy += v * v
            }
            if (energy < bestEnergy) {
                bestEnergy = energy
                best = start
            }
            start += QUIET_WINDOW / 2
        }
        return best + QUIET_WINDOW / 2
    }
}
