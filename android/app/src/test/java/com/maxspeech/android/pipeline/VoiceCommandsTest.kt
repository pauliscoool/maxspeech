package com.maxspeech.android.pipeline

import com.maxspeech.android.pipeline.VoiceCommands.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandsTest {
    @Test fun scratchThat() {
        assertEquals(Result.ScratchThat, VoiceCommands.check("Scratch that."))
        assertEquals(Result.ScratchThat, VoiceCommands.check("never mind"))
    }

    @Test fun punctuationAndLines() {
        assertEquals(Result.InsertText("\n"), VoiceCommands.check("new line"))
        assertEquals(Result.InsertText("\n\n"), VoiceCommands.check("New paragraph."))
        assertEquals(Result.InsertText("?"), VoiceCommands.check("question mark"))
    }

    @Test fun rewrite() {
        assertEquals(Result.Rewrite("formal"), VoiceCommands.check("Rewrite as formal"))
        assertEquals(Result.Rewrite("shorter and friendlier"), VoiceCommands.check("rewrite as shorter and friendlier."))
    }

    @Test fun ordinaryImperativesStayDictation() {
        for (text in listOf(
            "make it work for everyone",
            "make that happen tomorrow",
            "change to the next page",
            "make this a priority",
            "Make sure the history syncs. Make it fast.",
        )) {
            assertNull(text, VoiceCommands.check(text))
        }
    }

    @Test fun longSpeechStartingWithRewriteAsIsDictation() {
        val long = "rewrite as " + List(30) { "word" }.joinToString(" ")
        assertNull(VoiceCommands.check(long))
    }

    @Test fun advertisedTransformsFireOnlyAsWholeUtterances() {
        for (text in listOf("Make it formal.", "bullet that", "Translate to Spanish.", "all caps!")) {
            assertTrue(text, VoiceCommands.check(text) is Result.Rewrite)
        }
        for (text in listOf(
            "make it shorter than the last one we sent",
            "translate to Spanish the whole thing for the client tomorrow",
            "fix grammar later",
        )) {
            assertNull(text, VoiceCommands.check(text))
        }
    }

    @Test fun regularDictationIsNotACommand() {
        assertNull(VoiceCommands.check("I need a comma in my essay"))
        assertNull(VoiceCommands.check("make it"))
    }
}
