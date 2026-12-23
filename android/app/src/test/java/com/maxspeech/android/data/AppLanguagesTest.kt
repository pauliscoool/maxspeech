package com.maxspeech.android.data

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** A line missing in one language would show up in English there, and a lost %1$s would crash or hide a number. */
class AppLanguagesTest {
    private val res = File("src/main/res")

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun strings(tag: String): Map<String, String> {
        val dir = when (tag) { "en" -> "values"; "id" -> "values-in"; else -> "values-$tag" }
        return elements(File(res, "$dir/strings.xml"), "string").associate { it.getAttribute("name") to it.textContent }
    }

    private fun placeholders(text: String) = Regex("%\\d\\$[sd]").findAll(text).map { it.value }.toSortedSet()

    @Test fun everyLanguageHasEveryLine() {
        val en = strings("en").filterKeys { it != "app_name" }
        AppLocale.ALL.map { it.first }.filter { it != "en" }.forEach { tag ->
            val own = strings(tag)
            assertEquals(tag, en.keys, own.keys - "app_name")
            en.forEach { (key, text) ->
                assertTrue("$tag/$key is empty", own.getValue(key).isNotBlank())
                assertEquals("$tag/$key", placeholders(text), placeholders(own.getValue(key)))
            }
        }
    }

    @Test fun phoneSettingsOfferTheSameLanguages() {
        val listed = elements(File(res, "xml/locales_config.xml"), "locale").map { it.getAttribute("android:name") }
        assertEquals(AppLocale.ALL.map { it.first }, listed)
        assertEquals(20, listed.toSet().size)
    }
}
