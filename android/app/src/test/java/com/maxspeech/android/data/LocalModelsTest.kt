package com.maxspeech.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors desktop local_models.rs manifest test. */
class LocalModelsTest {
    @Test fun manifestIsHttpsHuggingFaceWithUniqueNames() {
        assertEquals(LocalModels.ALL.size, LocalModels.ALL.map { it.name }.toSet().size)
        for (f in LocalModels.ALL) {
            assertTrue(f.url, f.url.startsWith("https://huggingface.co/") && f.url.endsWith(f.name))
            assertTrue("pin a commit, not main: ${f.url}", Regex("/resolve/[0-9a-f]{40}/").containsMatchIn(f.url))
            assertTrue(f.bytes > 0)
            f.sha256?.let { assertEquals(64, it.length) }
        }
    }

    @Test fun offlineLanguagesCoverEnglishAndSlavicPicks() {
        for (c in listOf("en", "en-US", "ru", "uk", "bg", "de")) assertTrue(c, LocalModels.supportsLanguage(c))
        for (c in listOf("zh", "ja", "hi", "multi")) assertTrue(c, !LocalModels.supportsLanguage(c))
    }
}
