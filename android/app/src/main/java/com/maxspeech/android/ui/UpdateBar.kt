package com.maxspeech.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.Backdrop
import com.maxspeech.android.data.Updater
import com.maxspeech.android.ui.components.liquid.liquidGlass
import com.maxspeech.android.ui.theme.LocalMsColors
import kotlinx.coroutines.launch

/** What the card and the Check button in About share, so a manual check can bring the card back after "Later". */
object Updates {
    var release by mutableStateOf<Updater.Release?>(null)
    var later by mutableStateOf<String?>(null)
}

/** Card at the top of any screen when our server has a newer version. Checked each time the app is opened. */
@Composable
fun UpdateBar(backdrop: Backdrop, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val colors = LocalMsColors.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!busy) Updater.check().getOrNull()?.let { Updates.release = it }
        }
    }
    val r = Updates.release ?: return
    if (Updates.later == r.version) return

    val card = RoundedCornerShape(20.dp)
    val button = RoundedCornerShape(14.dp)
    Column(
        modifier.statusBarsPadding().padding(12.dp).fillMaxWidth()
            .liquidGlass(backdrop, card, light = colors.light).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("MaxSpeech ${r.version} is ready", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(status ?: "Your settings and history stay as they are.", color = colors.textDim, fontSize = 14.sp)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(button).border(1.dp, colors.textDim.copy(alpha = 0.4f), button)
                    .clickable(enabled = !busy, role = Role.Button) { Updates.later = r.version },
                contentAlignment = Alignment.Center,
            ) { Text("Later", color = colors.text, fontSize = 15.sp) }
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(button).background(colors.turquoise)
                    .clickable(enabled = !busy, role = Role.Button) {
                        if (!Updater.allowed(ctx)) {
                            status = "Allow installs from MaxSpeech, come back, then tap Update again."
                            return@clickable
                        }
                        busy = true
                        status = "Downloading…"
                        scope.launch {
                            val apk = Updater.download(ctx, r) { status = "Downloading… $it%" }
                            status = when {
                                apk == null -> "The download failed. Try again in a minute."
                                Updater.install(ctx, apk) -> "Installing… MaxSpeech closes when it's done."
                                else -> "The install didn't start. Try again."
                            }
                            busy = false
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Text(if (busy) "Working…" else "Update", color = Color(0xFF042F3A), fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}
