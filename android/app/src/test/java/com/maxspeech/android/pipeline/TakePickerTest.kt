package com.maxspeech.android.pipeline

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirrors desktop stt/pick.rs tests. */
class TakePickerTest {
    /** One word per half second. */
    private fun take(text: String, confidence: Double, language: String = ""): Take =
        Take(text, text.split(' ').mapIndexed { i, w -> HeardWord(w, confidence, i * 0.5, i * 0.5 + 0.4, language) })

    private val enRu = listOf("en", "ru")

    @Test fun plainEnglishUsesTheEnglishModel() {
        val mixed = take("he has bald knowledge", 0.80)
        val english = take("he has ball knowledge", 0.95)
        assertEquals(english, TakePicker.pick(mixed, mapOf("en" to english, "ru" to take("хи хэз бол нолич", 0.55)), enRu))
    }

    @Test fun plainRussianUsesTheRussianModel() {
        val russian = take("я приду завтра", 0.97)
        assertEquals(russian, TakePicker.pick(take("я приду завтро", 0.90), mapOf("en" to take("ya", 0.4), "ru" to russian), enRu))
    }

    @Test fun twoLanguagesInOneTakeKeepMixedMode() {
        val mixed = take("okay tell him this mándame el archivo hoy", 0.9)
        // The English model hears its half and goes silent for the rest.
        assertEquals(mixed, TakePicker.pick(mixed, mapOf("en" to take("okay tell him this", 0.99), "es" to take("oque tel jim dis mándame el archivo hoy", 0.93)), listOf("en", "es")))
        val alphabets = take("скинь мне pull request", 0.9)
        assertEquals(alphabets, TakePicker.pick(alphabets, mapOf("en" to take("skin me pull request", 0.95)), enRu))
    }

    @Test fun oneStrayForeignWordHandsTheTakeToAPickedLanguage() {
        val mixed = Take("సండ్ it", listOf(HeardWord("సండ్", 0.99, 0.0, 0.4), HeardWord("it", 0.99, 0.5, 0.9)))
        val english = take("send it", 0.7)
        assertEquals(english, TakePicker.pick(mixed, mapOf("en" to english), enRu))
    }

    @Test fun shortEnglishNeverTurnsIntoTheOtherLanguage() {
        val mixed = take("yeah for sure", 0.8, "en")
        assertEquals(mixed, TakePicker.pick(mixed, mapOf("en" to take("yeah sure", 0.7), "ru" to take("я фшо да", 0.99)), enRu))
        // Same alphabet: only when mixed mode heard it too, or it is clearly surer.
        val spanish = take("ya por si", 0.75)
        val enEs = listOf("en", "es")
        assertEquals("yeah for sure", TakePicker.pick(mixed, mapOf("en" to take("yeah for sure", 0.7), "es" to spanish), enEs).text)
        assertEquals(spanish, TakePicker.pick(take("ya por sí", 0.7, "es"), mapOf("en" to take("yeah for sure", 0.7), "es" to spanish), enEs))
        assertEquals(spanish, TakePicker.pick(take("ya por sí", 0.7, "en"), mapOf("en" to take("yeah for sure", 0.5), "es" to spanish), enEs))
    }

    @Test fun anUnsureModelDoesNotReplaceMixedMode() {
        val mixed = take("send the file now", 0.95)
        assertEquals(mixed, TakePicker.pick(mixed, mapOf("en" to take("sand a while no", 0.6)), enRu))
        assertEquals(mixed, TakePicker.pick(mixed, emptyMap(), enRu))
    }

    @Test fun mixedModeHearingNothingFallsBackToAModelThatHeardWords() {
        val nothing = Take("", emptyList())
        val english = take("yes", 0.8)
        assertEquals(english, TakePicker.pick(nothing, mapOf("en" to english), enRu))
        assertEquals(nothing, TakePicker.pick(nothing, emptyMap(), enRu))
    }
}
