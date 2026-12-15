package com.maxspeech.android.ui.tools

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.maxspeech.android.data.HistoryTotals
import com.maxspeech.android.data.PlanStatus
import com.maxspeech.android.pipeline.DictationPhase
import com.maxspeech.android.pipeline.DictationUi
import com.maxspeech.android.ui.components.DictateFab
import com.maxspeech.android.ui.components.GlassSurface
import com.maxspeech.android.ui.components.SurfaceCard
import com.maxspeech.android.ui.plan.UsageCard
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop

/** Desktop pages opened from Home. */
enum class Tool(val label: String, val icon: ImageVector) {
    Insights("Insights", Icons.Outlined.Insights),
    Commands("Commands", Icons.Outlined.RecordVoiceOver),
    Scratchpad("Scratchpad", Icons.Outlined.EditNote),
}

@Composable
fun ToolRow(onOpen: (Tool) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalMsColors.current
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Tool.entries.forEach { tool ->
            SurfaceCard(Modifier.weight(1f)) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onOpen(tool) }
                        .padding(horizontal = 6.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(tool.icon, contentDescription = null, tint = c.turquoise, modifier = Modifier.size(22.dp))
                    Text(tool.label, color = c.text, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ToolPage(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalMsColors.current
    Column(Modifier.fillMaxSize().msBackdrop(c).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = c.text)
            }
            Text(title, style = DisplayLarge, color = c.text)
        }
        Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Text(subtitle, color = c.textDim, fontSize = 14.sp, modifier = Modifier.padding(bottom = 16.dp))
            content()
        }
    }
}

@Composable
fun InsightsScreen(
    totals: HistoryTotals,
    activeDays: Int,
    streak: Int,
    plan: PlanStatus,
    onOpenPlan: () -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalMsColors.current
    ToolPage("Insights", "Your dictation rhythm at a glance.", onBack, Modifier.verticalScroll(rememberScrollState())) {
        UsageCard(plan, Modifier.fillMaxWidth(), onClick = onOpenPlan)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InsightCard("Words dictated", totals.words, "All time", c.turquoise, Modifier.weight(1f))
            InsightCard("Dictations", totals.entries, "Sessions saved", c.orange, Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InsightCard("Active days", activeDays, "Days with activity", c.turquoise, Modifier.weight(1f))
            InsightCard("Day streak", streak, "Days in a row", c.orange, Modifier.weight(1f))
        }
        Spacer(Modifier.height(120.dp))
    }
}

@Composable
private fun InsightCard(title: String, value: Int, hint: String, accent: Color, modifier: Modifier) {
    val c = LocalMsColors.current
    SurfaceCard(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = c.textDim, fontSize = 13.sp)
            Text("%,d".format(value), color = accent, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(hint, color = c.textDim, fontSize = 12.sp)
        }
    }
}

/** Same list as the desktop Transforms page; every phrase is checked against VoiceCommands in a test. */
internal val COMMANDS = listOf(
    "make it formal" to "Rewrites the last dictation in a professional tone",
    "make it shorter" to "Cuts the last dictation down to its key points",
    "make it casual" to "Loosens the tone for chat apps",
    "bullet that" to "Turns the last dictation into a bulleted list",
    "fix grammar" to "Corrects spelling, grammar and punctuation only. The wording stays yours",
    "summarize that" to "Boils the last dictation down to one or two sentences",
    "make it an email" to "Formats it as a short email with a greeting and sign-off",
    "translate to Spanish" to "Translates it. Other languages work too, like French or Japanese",
    "all caps" to "Makes the last dictation uppercase. Say “all lowercase” to flip it back",
    "scratch that" to "Deletes the last dictation",
    "new line" to "Adds a line break. “New paragraph” adds a blank line",
)

@Composable
fun CommandsScreen(onBack: () -> Unit) {
    val c = LocalMsColors.current
    ToolPage(
        "Voice commands",
        "Dictate first, then say one of these on its own. MaxSpeech edits what it just typed.",
        onBack,
        Modifier.verticalScroll(rememberScrollState()),
    ) {
        COMMANDS.forEach { (say, does) ->
            SurfaceCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("“$say”", color = c.turquoise, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(does, color = c.textDim, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        }
        Text(
            "Also works: make it longer, clearer, more polite, more direct or more confident, or “rewrite as” plus a " +
                "short instruction. A longer sentence that starts the same way is typed as normal dictation.",
            color = c.textDim,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(120.dp))
    }
}

/** Puts [spoken] at the cursor (replacing a selection), with a space when it would run into the word before. */
internal fun insertSpoken(field: TextFieldValue, spoken: String): TextFieldValue {
    val before = field.text.take(field.selection.min)
    val gap = if (before.isEmpty() || before.last().isWhitespace()) "" else " "
    val head = before + gap + spoken
    return TextFieldValue(head + field.text.drop(field.selection.max), TextRange(head.length))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScratchpadScreen(
    dictation: DictationUi,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTaken: () -> Unit,
    onCancel: () -> Unit,
    onCopy: (String) -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalMsColors.current
    val prefs = LocalContext.current.let { remember(it) { it.getSharedPreferences("maxspeech_scratchpad", Context.MODE_PRIVATE) } }
    var field by remember {
        val saved = prefs.getString("text", "").orEmpty()
        mutableStateOf(TextFieldValue(saved, TextRange(saved.length)))
    }
    fun change(next: TextFieldValue) {
        if (next.text != field.text) prefs.edit { putString("text", next.text) }
        field = next
    }

    // Only take text from a dictation started here, never one that belongs to another app.
    var mine by remember { mutableStateOf(false) }
    val stillMine by rememberUpdatedState(mine)
    val cancel by rememberUpdatedState(onCancel)
    DisposableEffect(Unit) { onDispose { if (stillMine) cancel() } }
    LaunchedEffect(dictation.phase) {
        if (!mine) return@LaunchedEffect
        when (dictation.phase) {
            DictationPhase.Confirm -> {
                change(insertSpoken(field, dictation.finalText))
                mine = false
                onTaken()
            }
            DictationPhase.Idle -> mine = false
            else -> Unit
        }
    }

    ToolPage("Scratchpad", "A quiet place to dump thoughts. Saved on this phone.", onBack, Modifier.imePadding()) {
        GlassSurface(Modifier.fillMaxWidth().weight(1f)) {
            BasicTextField(
                value = field,
                onValueChange = ::change,
                textStyle = TextStyle(color = c.text, fontSize = 16.sp, lineHeight = 24.sp),
                cursorBrush = SolidColor(c.turquoise),
                modifier = Modifier.fillMaxSize().padding(16.dp),
                decorationBox = { inner ->
                    Box {
                        if (field.text.isEmpty()) Text("Start typing or dictating…", color = c.textDim, fontSize = 16.sp)
                        inner()
                    }
                },
            )
        }
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(top = 12.dp, bottom = if (WindowInsets.isImeVisible) 12.dp else 96.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    !mine -> "${field.text.split(Regex("\\s+")).count { it.isNotEmpty() }} words"
                    dictation.phase == DictationPhase.Processing -> "Writing it down…"
                    else -> "Listening…"
                },
                color = c.textDim,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onCopy(field.text) }, enabled = field.text.isNotEmpty()) {
                Text("Copy all", color = if (field.text.isEmpty()) c.textDim else c.turquoise, fontSize = 14.sp)
            }
            DictateFab(
                phase = if (mine) dictation.phase else DictationPhase.Idle,
                onToggle = {
                    if (mine) {
                        onStop()
                    } else {
                        mine = true
                        onStart()
                    }
                },
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
