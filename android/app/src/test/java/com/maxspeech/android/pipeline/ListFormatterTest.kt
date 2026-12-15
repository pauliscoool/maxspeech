package com.maxspeech.android.pipeline

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListFormatterTest {
    @Test fun sharedGoldenCases() {
        // org.json is only a stub in unit tests; the file keeps one case per line.
        val case = Regex("""\{"name": "(.*)", "input": "(.*)", "output": "(.*)"\}""")
        val cases = case.findAll(File("../../shared/dictation/lists_golden.json").readText()).toList()
        assertTrue(cases.size > 25)
        for (c in cases) {
            val (name, input, output) = c.groupValues.drop(1).map { it.replace("\\n", "\n") }
            val out = ListFormatter.format(input)
            assertEquals(name, output, out)
            assertEquals("twice: $name", out, ListFormatter.format(out))
        }
    }

    @Test fun aiReplyMustKeepTheSpokenNumbers() {
        val list = "1. Open it. Wait.\n2. Close it."
        assertTrue(ListFormatter.keepsNumbering(list, "1. Open it and wait.\n2. Close it."))
        assertFalse(ListFormatter.keepsNumbering(list, "1. Open it.\n2. Wait.\n3. Close it."))
        assertTrue(ListFormatter.keepsNumbering("No list here.", "No list here."))
    }

    @Test fun localCleanupBeforeItKeepsTheMarkers() {
        val raw = "On CurseForge step one, go ahead and open CurseForge. Step two, press on the three dots."
        assertEquals(
            "On CurseForge:\n1. Open CurseForge.\n2. Press on the three dots.",
            ListFormatter.format(LocalCleanup.localSelfCorrect(raw)),
        )
    }
}
