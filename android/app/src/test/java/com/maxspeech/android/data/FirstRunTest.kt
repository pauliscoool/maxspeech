package com.maxspeech.android.data

import com.maxspeech.android.data.FirstRun.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstRunTest {
    private fun suggest(phone: String, lang: String?, source: String = "country", moved: Boolean = false) =
        FirstRun.suggest(phone, lang?.let { Answer(it, source) }, moved)

    @Test fun websiteChoiceBeatsThePhone() {
        assertEquals("uk", suggest("de-DE", "uk", "download"))
        assertEquals("en", suggest("de-DE", "en", "download"))
    }

    @Test fun phoneLanguageBeatsTheCountry() = assertNull(suggest("pl-PL", "uk"))

    @Test fun countryDecidesForEnglishAndUnknownPhones() {
        assertEquals("uk", suggest("en-US", "uk"))
        assertEquals("uk", suggest("sv-SE", "uk"))
    }

    @Test fun withoutAnAnswerThePhoneDecides() {
        assertNull(suggest("en-US", null))
        assertNull(suggest("fr-CA", null))
        assertNull(suggest("in-ID", "id"))
    }

    @Test fun junkIsIgnored() {
        for (junk in listOf("", "null", "xx", "UK", "../uk", "uk-UA")) assertNull(junk, suggest("en-US", junk, "download"))
        assertNull(suggest("en-US", "uk", "null"))
    }

    @Test fun aLateAnswerNeverOverrides() {
        assertNull(suggest("en-US", "uk", "download", moved = true))
        assertNull(suggest("en-US", "uk", moved = true))
    }

    @Test fun dictationFollowsTheLanguage() {
        assertEquals("uk", FirstRun.speechFor("uk"))
        assertEquals("sv", FirstRun.speechFor("sv-SE"))
        assertEquals("no", FirstRun.speechFor("nb-NO"))
        assertEquals("id", FirstRun.speechFor("in-ID"))
        assertNull(FirstRun.speechFor("ka-GE"))
    }
}
