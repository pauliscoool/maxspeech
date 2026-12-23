package com.maxspeech.android.data

import com.maxspeech.android.pipeline.AudioCapture
import com.maxspeech.android.pipeline.DictationController
import com.maxspeech.android.pipeline.LocalCleanup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OptTest {
    private fun with(opt: Opt, value: String) = AppSettings(opts = mapOf(opt to value))

    @Test fun keysAreUnique() = assertEquals(Opt.entries.size, Opt.entries.map { it.key }.toSet().size)

    @Test fun recordingLimitNeverGoesPastThePlan() {
        val plan = 3 * 60_000L
        assertEquals(plan, DictationController.takeLimitMs(plan, AppSettings()))
        assertEquals(60_000L, DictationController.takeLimitMs(plan, with(Opt.TakeLimit, "1")))
        assertEquals(plan, DictationController.takeLimitMs(plan, with(Opt.TakeLimit, "5")))
    }

    @Test fun oldHistoryIsOnlyCutWhenAsked() {
        val now = 100 * 86_400_000L
        assertEquals(0L, AppSettings().historyCutoff(now))
        assertEquals(93 * 86_400_000L, with(Opt.KeepHistory, "7").historyCutoff(now))
    }

    @Test fun resetKeepsPrivacyChoices() {
        listOf("save_history", "keep_history", "keep_audio", "sync_history", "block_shots")
            .forEach { assertTrue(it, it in SettingsRepository.KEEP_ON_RESET) }
        assertFalse("accent" in SettingsRepository.KEEP_ON_RESET)
    }

    @Test fun finalPeriodGoesButOtherEndingsStay() {
        assertEquals("On my way", LocalCleanup.dropFinalPeriod("On my way."))
        assertEquals("One. Two", LocalCleanup.dropFinalPeriod("One. Two."))
        assertEquals("Really?", LocalCleanup.dropFinalPeriod("Really?"))
        assertEquals("Wait...", LocalCleanup.dropFinalPeriod("Wait..."))
    }

    @Test fun quietRoomAfterLoudSpeechCountsAsSilence() {
        assertTrue(AudioCapture.isSpeech(0.05f, 0.08f))
        assertFalse(AudioCapture.isSpeech(0.01f, 0.08f))
        assertFalse(AudioCapture.isSpeech(0.004f, 0f))
    }
}
