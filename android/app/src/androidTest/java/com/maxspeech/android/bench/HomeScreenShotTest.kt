package com.maxspeech.android.bench

import android.graphics.Bitmap
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.HistoryEntity
import com.maxspeech.android.data.PlanStatus
import com.maxspeech.android.data.PlanTier
import com.maxspeech.android.ui.home.HomeScreen
import com.maxspeech.android.ui.theme.MaxSpeechTheme
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Home screen on the emulator with sample data: back arrow rules, slides that move on their own, gradient look. */
@RunWith(AndroidJUnit4::class)
class HomeScreenShotTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    init {
        val ua = inst.uiAutomation
        ua.serviceInfo = ua.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS }
    }

    private fun texts(node: AccessibilityNodeInfo?, out: MutableList<String> = mutableListOf()): List<String> {
        if (node == null) return out
        node.text?.let { out += it.toString() }
        node.contentDescription?.let { out += it.toString() }
        for (i in 0 until node.childCount) texts(node.getChild(i), out)
        return out
    }

    private fun shot(name: String) {
        val bmp = inst.uiAutomation.takeScreenshot()
        File(inst.targetContext.filesDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun launch(showBack: Boolean, block: () -> Unit) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setContent {
                    val settings = AppSettings()
                    MaxSpeechTheme(settings.theme, settings.glassAlpha, settings.blurStrength) {
                        HomeScreen(
                            name = "Paul",
                            history = List(8) { i -> HistoryEntity(id = i + 1L, text = "Sample dictation number ${i + 1} with a few words in it.", appName = "Gmail") },
                            totalWords = 1200, activeDays = emptyList(), onOpenTool = {},
                            wordsUsed = 1200, wordsLimit = 10_000,
                            plan = PlanStatus(PlanTier.Pro, 1200, 0),
                            onOpenPlan = {}, appCount = 3, overlayReady = true, a11yReady = true,
                            settings = settings, onOpenSettings = {}, onOpenStyleEdit = {}, onSelectStyleGroup = {},
                            onCopy = {}, onDelete = {}, onRetranscribe = {}, showBack = showBack,
                        )
                    }
                }
            }
            inst.waitForIdleSync()
            Thread.sleep(1_500)
            block()
        }
    }

    @Test fun noBackArrowWhenOpenedFromLauncher() = launch(showBack = false) {
        shot("home-launcher")
        val all = texts(inst.uiAutomation.rootInActiveWindow)
        assertTrue("tree is readable (Welcome text found)", all.any { it.startsWith("Welcome back") })
        assertFalse("Back arrow should be hidden", all.any { it == "Back" })
    }

    @Test fun backArrowWhenOpenedFromOtherApp() = launch(showBack = true) {
        shot("home-external")
        val all = texts(inst.uiAutomation.rootInActiveWindow)
        assertTrue("Back arrow should show; saw $all", all.any { it == "Back" })
    }

    @Test fun slidesAdvanceByThemselves() = launch(showBack = false) {
        val first = texts(inst.uiAutomation.rootInActiveWindow)
        assertTrue("first card is the usage card", first.any { it.contains("Pro", ignoreCase = true) || it.contains("words", ignoreCase = true) })
        assertFalse("second card not yet visible", first.any { it == "words dictated in total" })
        Thread.sleep(6_500)
        val second = texts(inst.uiAutomation.rootInActiveWindow)
        assertTrue("moved to the stats card by itself", second.any { it == "words dictated in total" })
        shot("home-after-5s")
    }

    @Test fun searchOpensWithoutJumping() = launch(showBack = false) {
        val ua = inst.uiAutomation
        ua.executeShellCommand("input tap 116 951").close()
        for ((i, wait) in listOf(60L, 90L, 150L, 300L, 700L).withIndex()) {
            Thread.sleep(wait)
            shot("search-$i")
        }
        val all = texts(ua.rootInActiveWindow)
        assertTrue("search field opened; saw $all", all.any { it.contains("Search") })
    }
}
