package com.maxspeech.android.bench

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxspeech.android.data.LocalModels
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real ~670 MB download, over whatever is already on the device. Only runs with `-e download 1`. */
@RunWith(AndroidJUnit4::class)
class ModelDownloadTest {
    @Test fun downloadEndsInstalled() {
        val inst = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("download") == "1")
        val ctx = inst.targetContext
        val files = { File(ctx.filesDir, "models").listFiles().orEmpty().joinToString { "${it.name}=${it.length()}" } }
        Log.i("ModelDownloadTest", "before: ${files()}")
        LocalModels.refresh(ctx)
        LocalModels.download(ctx, CoroutineScope(SupervisorJob()), wifiOnly = false)
        while (LocalModels.state.value.downloading) SystemClock.sleep(200)
        SystemClock.sleep(500) // refresh() runs right after downloading turns false
        Log.i("ModelDownloadTest", "after: ${files()} error=${LocalModels.state.value.error}")
        assertNull(LocalModels.state.value.error)
        assertTrue(LocalModels.state.value.installed && LocalModels.speechInstalled(ctx))
    }
}
