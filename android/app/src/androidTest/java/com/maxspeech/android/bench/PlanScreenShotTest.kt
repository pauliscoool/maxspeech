package com.maxspeech.android.bench

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxspeech.android.data.PlanStatus
import com.maxspeech.android.data.PlanTier
import com.maxspeech.android.ui.plan.PlanScreen
import com.maxspeech.android.ui.theme.MaxSpeechTheme
import com.maxspeech.android.data.UiTheme
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/** Screenshots of the Plan screen in each theme (filesDir/plan-*.png). Emulator only, no sign-in. */
@RunWith(AndroidJUnit4::class)
class PlanScreenShotTest {
    @Test fun planScreenScreenshots() {
        val inst = InstrumentationRegistry.getInstrumentation()
        for (theme in listOf(UiTheme.Dark, UiTheme.Light)) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity {
                    it.setContent {
                        MaxSpeechTheme(theme, glassAlpha = 1f) {
                            PlanScreen(PlanStatus(PlanTier.Starter, 1_234, 0), {}, {}, {}, {})
                        }
                    }
                }
                inst.waitForIdleSync()
                Thread.sleep(1_500)
                val shot = inst.uiAutomation.takeScreenshot()
                File(inst.targetContext.filesDir, "plan-${theme.name.lowercase()}.png").outputStream().use {
                    shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
