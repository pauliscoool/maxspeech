package com.maxspeech.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudSyncTest {
    private val at = 1_795_054_923_000L // 2026-11-19T02:22:03Z

    @Test fun parsesSupabaseTimestamps() {
        assertEquals(at, CloudSync.parseInstant("2026-11-19T02:22:03+00:00"))
        assertEquals(at, CloudSync.parseInstant("2026-11-19T02:22:03.000Z"))
        assertEquals(at, CloudSync.parseInstant("2026-11-19T04:22:03+02:00"))
    }

    @Test fun zonelessDesktopTimestampIsUtc() {
        assertEquals(at, CloudSync.parseInstant("2026-11-19 02:22:03"))
    }

    @Test fun junkIsNull() {
        assertNull(CloudSync.parseInstant(""))
        assertNull(CloudSync.parseInstant("yesterday"))
    }
}
