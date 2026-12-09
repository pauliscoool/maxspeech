package com.maxspeech.android.bench

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.ui.settings.LanguagePicker
import com.maxspeech.android.ui.theme.MaxSpeechTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Language picker with drawn flags: closed field shows the picked flags, the open sheet one flag per language. */
@RunWith(AndroidJUnit4::class)
class LanguageFlagsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun shot(name: String) {
        val bmp = inst.uiAutomation.takeScreenshot()
        File(inst.targetContext.filesDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun pickerShowsFlags() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setContent {
                    val s = AppSettings()
                    MaxSpeechTheme(s.theme, s.glassAlpha, s.blurStrength) {
                        Column(Modifier.padding(top = 120.dp, start = 16.dp, end = 16.dp)) {
                            LanguagePicker(listOf("en", "bg", "ko"), true, {})
                            androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
                            com.maxspeech.android.data.SttLanguages.ALL.forEach { l ->
                                androidx.compose.foundation.layout.Row(Modifier.padding(vertical = 3.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    com.maxspeech.android.ui.settings.LanguageFlag(l.code)
                                    androidx.compose.material3.Text("  " + l.label, color = androidx.compose.ui.graphics.Color.White)
                                }
                            }
                        }
                    }
                }
            }
            inst.waitForIdleSync(); Thread.sleep(2_000)
            shot("lang-closed")
            assertTrue(File(inst.targetContext.filesDir, "lang-closed.png").length() > 1000)
        }
    }
}
