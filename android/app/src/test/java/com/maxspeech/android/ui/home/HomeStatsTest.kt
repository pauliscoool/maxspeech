package com.maxspeech.android.ui.home

import com.maxspeech.android.data.HistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStatsTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    private fun row(text: String, ago: Long, failed: Boolean = false) =
        HistoryEntity(text = text, appName = "", createdAt = now - ago, failed = failed)

    @Test
    fun usesLifetimeTotalAndSkipsFailedToday() {
        val s = HomeStats.from(listOf(row("one two three", 0), row("ignored words", 0, failed = true)), 5000, listOf(now), now)
        assertEquals(5000, s.totalWords)
        assertEquals(3, s.todayWords)
    }

    @Test
    fun streakRunsBackFromYesterdayWhenQuietToday() {
        assertEquals(2, HomeStats.streak(listOf(now - 4 * day, now - 2 * day, now - day), now))
        assertEquals(0, HomeStats.from(listOf(row("a", day)), 1, listOf(now - day), now).todayWords)
    }
}
