package com.maxspeech.android.pipeline

import com.maxspeech.android.pipeline.SpokenNumbers.digits
import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirrors the tests in src-tauri/src/pipeline/numbers.rs — keep them in sync. */
class SpokenNumbersTest {
    @Test fun timesBecomeDigits() {
        assertEquals("let's talk in 1 hour", digits("let's talk in one hour"))
        assertEquals("I'll call you in 30 minutes.", digits("I'll call you in thirty minutes."))
        assertEquals("it takes two and a half hours", digits("it takes two and a half hours"))
        assertEquals("see you in 45 minutes, ok", digits("see you in forty-five minutes, ok"))
        assertEquals("1 hour later", digits("One hour later"))
        assertEquals("at 3 pm", digits("at three pm"))
        assertEquals("it is 250 dollars", digits("it is two hundred fifty dollars"))
        assertEquals("5 percent", digits("five percent"))
    }

    @Test fun bigAndLooseNumbersStayWords() {
        assertEquals("one billion dollars", digits("one billion dollars"))
        assertEquals("thirty million people", digits("thirty million people"))
        assertEquals("one of them is here", digits("one of them is here"))
        assertEquals("I have two cats", digits("I have two cats"))
        assertEquals("one, two, three go", digits("one, two, three go"))
        assertEquals("one day I will go", digits("one day I will go"))
        assertEquals("in 1 day", digits("in one day"))
        assertEquals("a hundred times", digits("a hundred times"))
    }

    @Test fun keepsLineBreaks() {
        assertEquals("in 1 hour\n\n- 30 minutes", digits("in one hour\n\n- thirty minutes"))
    }

    @Test fun biggerNumbersBecomeDigitsAnywhere() {
        assertEquals("I have 25 cats", digits("I have twenty five cats"))
        assertEquals("we sold 99.", digits("we sold ninety nine."))
    }

    @Test fun localCleanupKeepsTimeDigits() {
        assertEquals("call me in 1 hour", LocalCleanup.localAsrCleanup("call me in 1 hour"))
        assertEquals("call me in 30 minutes", LocalCleanup.localAsrCleanup("call me in thirty minutes"))
    }
}
