package com.maxspeech.android.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun comparesBetaVersions() {
        assertTrue(Updater.newer("0.6.13-beta", "0.6.12-beta"))
        assertTrue(Updater.newer("0.6.10-beta", "0.6.9-beta"))
        assertTrue(Updater.newer("1.0.0", "0.9.9-beta"))
        assertFalse(Updater.newer("0.6.12-beta", "0.6.12-beta"))
        assertFalse(Updater.newer("0.6.11-beta", "0.6.12-beta"))
        assertFalse(Updater.newer("junk", "0.6.12-beta"))
    }
}
