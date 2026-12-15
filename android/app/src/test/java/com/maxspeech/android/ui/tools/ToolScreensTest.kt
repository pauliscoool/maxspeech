package com.maxspeech.android.ui.tools

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.maxspeech.android.pipeline.VoiceCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ToolScreensTest {
    @Test
    fun everyListedCommandIsRecognised() {
        COMMANDS.forEach { (say, _) -> assertNotNull(say, VoiceCommands.check(say)) }
    }

    @Test
    fun spokenTextGoesInAtTheCursor() {
        val r = insertSpoken(TextFieldValue("Buy today", TextRange(3)), "milk")
        assertEquals("Buy milk today", r.text)
        assertEquals(TextRange(8), r.selection)
    }

    @Test
    fun spokenTextReplacesTheSelection() {
        assertEquals("new", insertSpoken(TextFieldValue("old", TextRange(0, 3)), "new").text)
    }
}
