package com.maxspeech.android.ui.tools

import androidx.compose.runtime.MutableState
import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.pressable
import com.maxspeech.android.ui.components.SubPage
import androidx.annotation.StringRes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.TextAutoSize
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
enum class Tool(@StringRes val label: Int, val icon: Ico) {
    Insights(R.string.tool_insights, Ico.Chart),
    Commands(R.string.tool_commands, Ico.Voice),
    Scratchpad(R.string.tool_scratchpad, Ico.Note),
}

@Composable
fun ToolRow(onOpen: (Tool) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalMsColors.current
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Tool.entries.forEach { tool ->
            val press = remember { MutableInteractionSource() }
            SurfaceCard(Modifier.weight(1f)) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .pressable(press) { onOpen(tool) }
                        .padding(horizontal = 6.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MsIcon(tool.icon, c.turquoise, press = press)
                    Text(
                        stringResource(tool.label), color = c.text, maxLines = 1, softWrap = false,
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 13.sp, stepSize = 0.5.sp),
                    )
                }
            }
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
    SubPage(stringResource(R.string.tool_insights), stringResource(R.string.insights_body), onBack, Modifier.verticalScroll(rememberScrollState())) {
        UsageCard(plan, Modifier.fillMaxWidth(), onClick = onOpenPlan)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InsightCard(stringResource(R.string.insights_words), totals.words, stringResource(R.string.insights_words_hint), c.turquoise, Modifier.weight(1f))
            InsightCard(stringResource(R.string.insights_count), totals.entries, stringResource(R.string.insights_count_hint), c.orange, Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InsightCard(stringResource(R.string.insights_days), activeDays, stringResource(R.string.insights_days_hint), c.turquoise, Modifier.weight(1f))
            InsightCard(stringResource(R.string.home_streak), streak, stringResource(R.string.insights_streak_hint), c.orange, Modifier.weight(1f))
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
            Text("%,d".format(AppLocale.forNumbers(), value), color = accent, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(hint, color = c.textDim, fontSize = 12.sp)
        }
    }
}

/** Same list as the desktop Transforms page; every phrase is checked against VoiceCommands in a test. */
internal val COMMANDS = listOf(
    "make it formal" to R.string.command_formal,
    "make it shorter" to R.string.command_shorter,
    "make it casual" to R.string.command_casual,
    "bullet that" to R.string.command_bullets,
    "fix grammar" to R.string.command_grammar,
    "summarize that" to R.string.command_summary,
    "make it an email" to R.string.command_email,
    "translate to Spanish" to R.string.command_translate,
    "all caps" to R.string.command_caps,
    "scratch that" to R.string.command_scratch,
    "new line" to R.string.command_line,
)

@Composable
fun CommandsScreen(onBack: () -> Unit) {
    val c = LocalMsColors.current
    SubPage(
        stringResource(R.string.commands_title),
        stringResource(R.string.commands_body),
        onBack,
        Modifier.verticalScroll(rememberScrollState()),
    ) {
        COMMANDS.forEach { (say, does) ->
            SurfaceCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("“$say”", color = c.turquoise, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(does), color = c.textDim, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        }
        Text(
            stringResource(R.string.commands_more),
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

/** True from starting a dictation on this screen until its text arrives. Text spoken for another app is never taken. */
@Composable
internal fun rememberOwnTake(dictation: DictationUi, onCancel: () -> Unit, onText: (String) -> Unit): MutableState<Boolean> {
    val mine = remember { mutableStateOf(false) }
    val cancel by rememberUpdatedState(onCancel)
    DisposableEffect(Unit) { onDispose { if (mine.value) cancel() } }
    LaunchedEffect(dictation.phase) {
        if (!mine.value) return@LaunchedEffect
        when (dictation.phase) {
            DictationPhase.Confirm -> {
                onText(dictation.finalText)
                mine.value = false
            }
            DictationPhase.Idle -> mine.value = false
            else -> Unit
        }
    }
    return mine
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

    var mine by rememberOwnTake(dictation, onCancel) {
        change(insertSpoken(field, it))
        onTaken()
    }

    SubPage(stringResource(R.string.tool_scratchpad), stringResource(R.string.scratch_body), onBack, Modifier.imePadding()) {
        GlassSurface(Modifier.fillMaxWidth().weight(1f)) {
            BasicTextField(
                value = field,
                onValueChange = ::change,
                textStyle = TextStyle(color = c.text, fontSize = 16.sp, lineHeight = 24.sp),
                cursorBrush = SolidColor(c.turquoise),
                modifier = Modifier.fillMaxSize().padding(16.dp),
                decorationBox = { inner ->
                    Box {
                        if (field.text.isEmpty()) Text(stringResource(R.string.scratch_hint), color = c.textDim, fontSize = 16.sp)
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
                    !mine -> stringResource(R.string.home_words, field.text.split(Regex("\\s+")).count { it.isNotEmpty() })
                    dictation.phase == DictationPhase.Processing -> stringResource(R.string.scratch_writing)
                    else -> stringResource(R.string.scratch_listening)
                },
                color = c.textDim,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onCopy(field.text) }, enabled = field.text.isNotEmpty()) {
                Text(stringResource(R.string.scratch_copy), color = if (field.text.isEmpty()) c.textDim else c.turquoise, fontSize = 14.sp)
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
