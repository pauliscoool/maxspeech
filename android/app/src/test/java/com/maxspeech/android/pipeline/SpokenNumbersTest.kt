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
        assertEquals("it is \$250", digits("it is two hundred fifty dollars"))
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

    @Test fun pricesGetTheSign() {
        assertEquals("It's \$15 per person, Peter.", digits("It's fifteen dollars per person, Peter."))
        assertEquals("it's \$15.", digits("it's 15 dollars."))
        assertEquals("it's \$15 each", digits("it's \$15 each"))
        assertEquals("\$1", digits("one dollar"))
        assertEquals("\$15.50 each", digits("fifteen dollars and fifty cents each"))
        assertEquals("\$2.05.", digits("two dollars five cents."))
        assertEquals("50 cents", digits("fifty cents"))
        assertEquals("\$250", digits("two hundred and fifty dollars"))
        assertEquals("\$150", digits("a hundred and fifty dollars"))
        assertEquals("\$1,500", digits("fifteen hundred dollars"))
        assertEquals("\$1,500", digits("one thousand five hundred dollars"))
        assertEquals("\$20,000", digits("twenty thousand dollars"))
        assertEquals("\$10 to \$15", digits("ten to fifteen dollars"))
        assertEquals("between \$5 and \$10", digits("between five and ten dollars"))
        assertEquals("100 and \$200", digits("one hundred and two hundred dollars"))
        assertEquals("five thousand people", digits("five thousand people"))
        assertEquals("two million dollars", digits("two million dollars"))
        assertEquals("the Dollar Tree", digits("the Dollar Tree"))
        assertEquals("it's \$15", LocalCleanup.localAsrCleanup("it's \$15"))
        assertEquals("it's \$15", LocalCleanup.localAsrCleanup("it's fifteen dollars"))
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
