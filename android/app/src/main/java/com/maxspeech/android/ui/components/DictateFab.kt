package com.maxspeech.android.ui.components

import com.maxspeech.android.R
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.theme.LocalMsColors
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.maxspeech.android.pipeline.DictationPhase
import com.maxspeech.android.ui.theme.Orange

/**
 * Always-visible mic control for in-app dictation.
 * Tap toggles: idle → listen, listening → finish, confirm → paste/confirm.
 */
@Composable
fun DictateFab(
    phase: DictationPhase,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = phase == DictationPhase.Listening ||
        phase == DictationPhase.Processing ||
        phase == DictationPhase.Confirm
    val scale by animateFloatAsState(
        targetValue = if (active) 1.06f else 1f,
        animationSpec = tween(180),
        label = "dictateFabScale",
    )
    val bg = when (phase) {
        DictationPhase.Confirm -> Orange
        DictationPhase.Listening, DictationPhase.Processing -> Orange
        else -> LocalMsColors.current.turquoise
    }
    val icon = when (phase) {
        DictationPhase.Confirm -> Ico.Check
        DictationPhase.Listening, DictationPhase.Processing -> Ico.Stop
        else -> Ico.MicSolid
    }
    val label = when (phase) {
        DictationPhase.Confirm -> R.string.mic_confirm
        DictationPhase.Listening, DictationPhase.Processing -> R.string.mic_stop
        else -> R.string.mic_start
    }.let { stringResource(it) }
    val press = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(58.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(bg)
            .pressable(press, onClick = onToggle)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        MsIcon(icon, Color.White, Modifier.size(26.dp), press = press)
    }
}
