package com.maxspeech.android.pipeline

import com.maxspeech.android.data.PlanTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPiecesTest {
    private fun pcm(seconds: Int, gapAt: Int? = null): ByteArray {
        val sr = LocalPieces.SAMPLE_RATE
        val out = ByteArray(seconds * sr * 2)
        for (i in 0 until seconds * sr) {
            val silent = gapAt != null && i in gapAt until gapAt + sr / 4
            val v = if (silent) 0 else 8_000
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    @Test fun cutsInThePauseBetweenWords() {
        val gap = 11 * LocalPieces.SAMPLE_RATE
        assertNull(LocalPieces.nextCut(pcm(13), 0))
        val cut = LocalPieces.nextCut(pcm(20, gap), 0)!!
        assertTrue("cut $cut", cut in gap until gap + LocalPieces.SAMPLE_RATE / 4)
    }

    @Test fun fiveMinutesSplitsIntoBoundedPieces() {
        val long = pcm(300)
        var from = 0
        while (true) {
            val c = LocalPieces.nextCut(long, from) ?: break
            assertTrue(c - from in LocalPieces.PIECE_MIN..LocalPieces.PIECE_MAX)
            from = c
        }
        assertTrue(long.size / 2 - from < LocalPieces.PIECE_MAX)
    }

    @Test fun takeCapsByPlanAndEngine() {
        assertEquals(300_000L, PlanTier.Free.maxTakeMs(local = false))
        assertEquals(300_000L, PlanTier.Starter.maxTakeMs(local = false))
        assertEquals(600_000L, PlanTier.Pro.maxTakeMs(local = false))
        assertEquals(600_000L, PlanTier.Max.maxTakeMs(local = false))
        assertEquals(300_000L, PlanTier.Max.maxTakeMs(local = true))
    }
}
