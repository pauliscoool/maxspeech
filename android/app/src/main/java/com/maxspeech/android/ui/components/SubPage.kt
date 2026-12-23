package com.maxspeech.android.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.R
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop

/** Clickable that shares its presses, so an [MsIcon] inside can play along. */
@Composable
fun Modifier.pressable(
    press: MutableInteractionSource,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClick: () -> Unit,
): Modifier = clickable(press, LocalIndication.current, enabled, role = role, onClick = onClick)

@Composable
fun MsIconButton(
    icon: Ico,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalMsColors.current.text,
    enabled: Boolean = true,
) {
    val press = remember { MutableInteractionSource() }
    IconButton(onClick, modifier, enabled = enabled, interactionSource = press) {
        MsIcon(icon, tint, contentDescription = label, press = press)
    }
}

/** A page that slides in over its parent: back arrow, title, one line of help. */
@Composable
fun SubPage(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalMsColors.current
    Column(Modifier.fillMaxSize().msBackdrop(c).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            MsIconButton(Ico.Back, stringResource(R.string.back), onBack)
            Text(title, style = DisplayLarge, color = c.text, modifier = Modifier.semantics { heading() })
        }
        Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            if (subtitle.isNotEmpty()) {
                Text(subtitle, color = c.textDim, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 16.dp))
            }
            content()
        }
    }
}
