package com.maxspeech.android.pipeline

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLevelerTest {
    /** Syllables (120 ms on, 60 ms off) at a peak level in dBFS, over steady room noise. */
    private fun speech(secs: Double, levelDb: Float, noiseDb: Float): ShortArray {
        val amp = 10f.pow(levelDb / 20f)
        val noise = 10f.pow(noiseDb / 20f)
        val random = java.util.Random(1)
        return ShortArray((secs * 16_000).toInt()) { i ->
            val voice = if (i % 2880 < 1920) amp * sin(i * 0.31f) else 0f
            ((voice + noise * (random.nextFloat() * 2 - 1)) * 32767f).toInt().toShort()
        }
    }

    private fun rmsDb(s: ShortArray, from: Int = 0): Double {
        val e = (from until s.size).sumOf { (s[it] / 32768.0).pow(2) } / (s.size - from)
        return 10 * log10(e.coerceAtLeast(1e-10))
    }

    /** The on-device model gets the untouched mic at positions found in the leveled audio. */
    @Test fun outputLinesUpWithTheMicSampleForSample() {
        val mic = ShortArray(16_000).also { m -> listOf(777, 5_000, 15_999).forEach { m[it] = 300 } }
        val l = VoiceLeveler()
        val out = mic.toList().chunked(441).flatMap { l.process(it.toShortArray()).toList() }
        assertTrue("${out.size}", mic.size - out.size in 0 until 160)
        assertTrue(out.indices.filter { out[it] != 0.toShort() } == out.indices.filter { mic[it] != 0.toShort() })
    }

    @Test fun nearAndFarVoicesComeOutEquallyLoud() {
        val levels = listOf(-10f, -25f, -40f, -50f).map { rmsDb(VoiceLeveler().process(speech(3.0, it, -75f)), 16_000) }
        assertTrue("$levels", levels.max() - levels.min() < 3)
        assertTrue("$levels", levels.min() > -26 && levels.max() < -16)
    }

    @Test fun walkingAwayMidTakeKeepsTheLevel() {
        val l = VoiceLeveler()
        val near = rmsDb(l.process(speech(4.0, -15f, -75f)), 32_000)
        val far = rmsDb(l.process(speech(6.0, -42f, -75f)), 64_000)
        assertTrue("near $near far $far", abs(near - far) < 4)
    }

    @Test fun aSilentRoomOrAFanStaysQuiet() {
        for (noise in listOf(-100f, -75f, -60f, -48f)) {
            val out = rmsDb(VoiceLeveler().process(speech(4.0, -100f, noise)), 8_000)
            assertTrue("noise $noise came out at $out", out < -44)
        }
    }

    private fun heard(pcm: ShortArray) = pcm.toList().chunked(1_600).count { w -> rmsDb(w.toShortArray()) > -39.4 } >= 3

    /** A take can open in the middle of a word. */
    @Test fun aFarWordThatOpensTheTakeCountsWhenTheRoomIsKnown() {
        val before = VoiceLeveler().also { it.process(speech(1.0, -100f, -68f)) }
        // One 350 ms syllable with no dip in it to learn the room from.
        val syllable = speech(0.12, -46f, -68f)
        val word = syllable + syllable + syllable
        assertTrue(heard(VoiceLeveler(before.roomDb).process(word)))
        assertTrue(!heard(VoiceLeveler().process(word)))
    }

    /** Some mics send zeros for 500 ms after they open; that is not a -100 dB room. */
    @Test fun aMicThatWakesUpSilentDoesNotTurnTheRoomIntoVoice() {
        for (noise in listOf(-65f, -56f, -48f)) {
            val l = VoiceLeveler()
            val out = l.process(ShortArray(8_037) + speech(3.0, -100f, noise))
            assertTrue("room $noise came out as voice", !heard(out))
            assertTrue("room $noise measured as ${l.roomDb}", abs(l.roomDb!! - noise) < 8)
        }
    }

    @Test fun chunkSizesDoNotChangeTheResult() {
        val x = speech(1.0, -30f, -70f)
        val l = VoiceLeveler()
        val parts = x.toList().chunked(73).flatMap { l.process(it.toShortArray()).toList() }
        assertArrayEquals(VoiceLeveler().process(x), parts.toShortArray())
    }
}
