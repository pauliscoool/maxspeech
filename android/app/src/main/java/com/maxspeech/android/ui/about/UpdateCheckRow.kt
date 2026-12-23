package com.maxspeech.android.ui.about

import com.maxspeech.android.R
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.pressable
import android.os.SystemClock
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.BuildConfig
import com.maxspeech.android.data.Updater
import com.maxspeech.android.ui.Updates
import com.maxspeech.android.ui.theme.LocalMsColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One full spin, so a fast answer doesn't just flash. */
private const val MIN_CHECK_MS = 900L

/** Pause after a check before the next one, so the button can't be hammered. */
private const val PAUSE_MS = 5_000L

/** Desktop "About & updates" row: same wording, spinner and scan line. */
@Composable
fun UpdateCheckRow() {
    val c = LocalMsColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val press = remember { MutableInteractionSource() }
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    var wait by remember { mutableIntStateOf(0) }
    LaunchedEffect(Updates.nextCheckAt) {
        while (true) {
            val left = Updates.nextCheckAt - SystemClock.elapsedRealtime()
            wait = ((left + 999) / 1_000).toInt().coerceAtLeast(0)
            if (wait == 0) break
            delay(100)
        }
    }

    fun check() {
        checking = true
        message = null
        scope.launch {
            val minimum = launch { delay(MIN_CHECK_MS) }
            val result = Updater.check()
            minimum.join()
            val found = result.getOrNull()
            if (found != null) {
                Updates.release = found
                Updates.later = null
            }
            failed = result.isFailure
            message = when {
                failed -> ctx.getString(R.string.about_check_failed)
                found != null -> ctx.getString(R.string.about_available, found.version)
                else -> ctx.getString(R.string.about_latest)
            }
            Updates.nextCheckAt = SystemClock.elapsedRealtime() + PAUSE_MS
            wait = (PAUSE_MS / 1_000).toInt()
            checking = false
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("MaxSpeech", color = c.text, fontSize = 15.sp)
                Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), color = c.textDim, fontSize = 12.sp)
            }
            val ink by animateColorAsState(if (checking) c.turquoise else if (wait > 0) c.textDim else c.text, tween(200), label = "checkInk")
            Row(
                Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(50))
                    .background(c.surface2)
                    .pressable(press, enabled = !checking && wait == 0, onClick = ::check)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (checking) ConicSpinner(ink) else MsIcon(if (wait > 0) Ico.Clock else Ico.Sync, ink, Modifier.size(14.dp), press = press)
                Text(
                    when {
                        checking -> stringResource(R.string.about_checking)
                        wait > 0 -> stringResource(R.string.about_wait, wait)
                        else -> stringResource(R.string.about_check)
                    },
                    color = ink, fontSize = 13.sp,
                )
            }
        }
        if (checking) ScanLine(c.turquoise)
        message?.let {
            Text(
                it,
                color = if (failed) c.error else c.textDim,
                fontSize = 12.sp,
                modifier = Modifier
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun ConicSpinner(color: Color) {
    val angle by rememberInfiniteTransition(label = "checkSpin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "checkSpinAngle",
    )
    Canvas(Modifier.size(14.dp)) {
        val ring = 2.dp.toPx()
        rotate(angle) {
            drawArc(
                Brush.sweepGradient(0f to Color.Transparent, 300f / 360f to color, 1f to Color.Transparent),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(ring / 2, ring / 2),
                size = Size(size.width - ring, size.height - ring),
                style = Stroke(ring),
            )
        }
    }
}

@Composable
private fun ScanLine(color: Color) {
    val x by rememberInfiniteTransition(label = "checkScan").animateFloat(
        -1f, 2.9f, infiniteRepeatable(tween(1400, easing = CubicBezierEasing(0.45f, 0f, 0.55f, 1f))), label = "checkScanX",
    )
    Box(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
        Canvas(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f))) {
            val w = size.width * 0.35f
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, color, Color.Transparent), x * w, x * w + w),
                topLeft = Offset(x * w, 0f),
                size = Size(w, size.height),
            )
        }
    }
}
