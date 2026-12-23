package com.maxspeech.android.data

import com.maxspeech.android.pipeline.DeepgramClient
import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirrors desktop stt/deepgram.rs resolve tests. */
class SttLanguagesTest {
    @Test fun singlePickUsesItsOwnModelEvenWithMultilingualOn() {
        // Was "multi": a Bulgarian-only user got the multilingual model.
        assertEquals("bg" to emptyList<String>(), SttLanguages.resolve(true, listOf("bg")))
    }

    @Test fun twoPicksAreMultiWithHintsEnglishFirst() {
        assertEquals("multi" to listOf("en", "ru"), SttLanguages.resolve(true, listOf("ru", "en")))
    }

    @Test fun languagesOutsideTheOldMultiListStillCodeSwitch() {
        assertEquals("multi" to listOf("en", "uk"), SttLanguages.resolve(true, listOf("en", "uk")))
    }

    @Test fun multilingualOffWithStaleListPrefersEnglish() {
        assertEquals("en" to emptyList<String>(), SttLanguages.resolve(false, listOf("ru", "en")))
        assertEquals("ru" to emptyList<String>(), SttLanguages.resolve(false, listOf("ru", "de")))
    }

    @Test fun unknownCodesAreDroppedAndCapped() {
        assertEquals("en" to emptyList<String>(), SttLanguages.resolve(true, listOf("xx", "EN ")))
        assertEquals(5, SttLanguages.resolve(true, listOf("en", "es", "fr", "de", "it", "nl")).second.size)
    }

    @Test fun persianForEnglishIsOffLanguage() {
        assertEquals(true, SttLanguages.offLanguage("یهفیکن در بیناسفی پرآنگوس گجان", listOf("en", "ru")))
        assertEquals(false, SttLanguages.offLanguage("Okay let me know", listOf("en", "ru")))
        assertEquals(false, SttLanguages.offLanguage("Привет, okay let me know", listOf("en", "ru")))
        assertEquals(true, SttLanguages.offLanguage("Привет как дела", listOf("en", "es")))
        assertEquals(false, SttLanguages.offLanguage("", listOf("en")))
    }

    @Test fun newLanguagesKeepTheirOwnScript() {
        assertEquals(false, SttLanguages.offLanguage("வணக்கம் எப்படி இருக்கிறீர்கள்", listOf("ta")))
        assertEquals(false, SttLanguages.offLanguage("שלום מה שלומך", listOf("en", "he")))
        assertEquals(true, SttLanguages.offLanguage("שלום מה שלומך", listOf("en", "el")))
        assertEquals(false, SttLanguages.offLanguage("Добар дан како сте", listOf("sr")))
    }

    @Test fun queryCarriesHints() {
        assertEquals("language=multi&language_hint=en&language_hint=es", DeepgramClient.languageQuery("multi", listOf("en", "es")))
        assertEquals("language=bg", DeepgramClient.languageQuery("bg", emptyList()))
    }
}
