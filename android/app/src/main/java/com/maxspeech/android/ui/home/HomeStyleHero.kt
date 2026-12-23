package com.maxspeech.android.ui.home

import com.maxspeech.android.R
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.pressable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.StyleGroupId
import com.maxspeech.android.data.StyleGroups
import com.maxspeech.android.ui.style.LogoSwirl
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.Orange

@Composable
fun HomeStyleHero(
    settings: AppSettings,
    onSelectGroup: (StyleGroupId) -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMsColors.current
    val current = StyleGroupId.parse(settings.homeStyleGroup)
    val press = remember { MutableInteractionSource() }

    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StyleGroupId.entries.forEach { id ->
                    val on = id == current
                    Text(
                        stringResource(id.title),
                        color = if (on) c.turquoise else c.textDim,
                        fontSize = 12.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (on) c.turquoise.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { onSelectGroup(id) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            AnimatedContent(
                targetState = current,
                transitionSpec = {
                    val forward = targetState.ordinal >= initialState.ordinal
                    val enterSlide = if (forward) {
                        slideInHorizontally(tween(420, easing = FastOutSlowInEasing)) { it / 3 }
                    } else {
                        slideInHorizontally(tween(420, easing = FastOutSlowInEasing)) { -it / 3 }
                    }
                    val exitSlide = if (forward) {
                        slideOutHorizontally(tween(340, easing = FastOutSlowInEasing)) { -it / 3 }
                    } else {
                        slideOutHorizontally(tween(340, easing = FastOutSlowInEasing)) { it / 3 }
                    }
                    (fadeIn(tween(380, easing = FastOutSlowInEasing)) + enterSlide) togetherWith
                        (fadeOut(tween(300, easing = FastOutSlowInEasing)) + exitSlide)
                },
                label = "homeStyleGroup",
                modifier = Modifier.fillMaxWidth(),
            ) { group ->
                GroupPanel(group = group, settings = settings)
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(44.dp)
                .clip(CircleShape)
                .background(c.surface2)
                .pressable(press, onClick = onEdit),
            contentAlignment = Alignment.Center,
        ) {
            MsIcon(Ico.Pencil, c.text, Modifier.size(18.dp), stringResource(R.string.home_edit_style), press)
        }
    }
}

@Composable
private fun GroupPanel(group: StyleGroupId, settings: AppSettings) {
    val c = LocalMsColors.current
    val def = StyleGroups.def(group)
    val tone = when (group) {
        StyleGroupId.Messaging -> settings.styleToneMessaging
        StyleGroupId.Email -> settings.styleToneEmail
        StyleGroupId.Work -> settings.styleToneWork
        StyleGroupId.Social -> settings.styleToneSocial
    }
    Column(Modifier.fillMaxWidth().padding(end = 44.dp)) {
        Text(
            "${stringResource(group.title)} · ${stringResource(StyleGroups.labelForTone(tone))}",
            color = c.text,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(group.subtitle) + "  ·  " + def.brands.take(4).joinToString(", ") { it.label },
            color = c.textDim,
            fontSize = 12.sp,
            maxLines = 2,
        )
    }
}
