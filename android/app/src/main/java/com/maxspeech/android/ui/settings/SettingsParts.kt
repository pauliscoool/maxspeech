package com.maxspeech.android.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.R
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.Opt
import com.maxspeech.android.ui.components.GlassSurface
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.pressable
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.TitleSmall

@Composable
internal fun Section(title: String) {
    Text(
        title,
        style = TitleSmall,
        color = LocalMsColors.current.textDim,
        modifier = Modifier.padding(top = 22.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
internal fun Card(content: @Composable ColumnScope.() -> Unit) {
    GlassSurface(Modifier.fillMaxWidth()) { Column(Modifier.padding(vertical = 6.dp), content = content) }
}

/** A row that opens something. The icon plays when it is pressed, and once when the menu first appears. */
@Composable
internal fun MenuRow(
    icon: Ico,
    title: String,
    subtitle: String,
    enterDelay: Int = -1,
    tint: Color = LocalMsColors.current.turquoise,
    status: String? = null,
    arrow: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalMsColors.current
    val press = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .pressable(press, enabled, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(tint.copy(alpha = 0.13f)), Alignment.Center) {
            MsIcon(icon, tint, Modifier.size(21.dp), press = press, enterDelay = enterDelay)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = c.textDim, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 1.dp))
        }
        status?.let { Text(it, color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        if (arrow) MsIcon(Ico.Chevron, c.textDim, Modifier.size(18.dp), press = press)
    }
}

@Composable
internal fun ToggleRow(
    title: String,
    desc: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val c = LocalMsColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, desc, Modifier.weight(1f).padding(end = 12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = c.turquoise, checkedThumbColor = c.onAccent),
        )
    }
}

/** On/off setting stored in [Opt]. */
@Composable
internal fun OptToggle(settings: AppSettings, opt: Opt, title: String, desc: String, enabled: Boolean = true, onSet: (Opt, String) -> Unit) {
    ToggleRow(title, desc, enabled && settings.isOn(opt), enabled) { onSet(opt, if (it) "on" else "off") }
}

@Composable
private fun RowText(title: String, desc: String, modifier: Modifier = Modifier) {
    val c = LocalMsColors.current
    Column(modifier) {
        Text(title, color = c.text, fontSize = 16.sp)
        if (desc.isNotEmpty()) Text(desc, color = c.textDim, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Setting with a few values, shown as buttons under its title. */
@Composable
internal fun OptChoice(
    settings: AppSettings,
    opt: Opt,
    title: String,
    desc: String = "",
    values: List<String> = opt.values.asList(),
    label: @Composable (String) -> String,
    onSet: (Opt, String) -> Unit,
) = ChoiceRow(title, desc, values, settings[opt], label) { onSet(opt, it) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChoiceRow(
    title: String,
    desc: String,
    values: List<String>,
    selected: String,
    label: @Composable (String) -> String,
    onPick: (String) -> Unit,
) {
    val c = LocalMsColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp)) {
        if (title.isNotEmpty()) RowText(title, desc)
        FlowRow(
            Modifier.padding(top = if (title.isEmpty()) 0.dp else 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            values.forEach { value ->
                val on = selected == value
                val shape = RoundedCornerShape(50)
                Box(
                    Modifier
                        .clip(shape)
                        .background(if (on) c.turquoise.copy(alpha = 0.18f) else c.surface2)
                        .border(1.dp, if (on) c.turquoise.copy(alpha = 0.55f) else c.hairline, shape)
                        .selectable(on, role = Role.RadioButton) { onPick(value) }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp),
                    Alignment.Center,
                ) { Text(label(value), color = if (on) c.turquoise else c.text, fontSize = 14.sp) }
            }
        }
    }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    body: String,
    action: String,
    onConfirm: () -> Unit,
    destructive: Boolean = true,
    onClose: () -> Unit,
) {
    val c = LocalMsColors.current
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = c.surface,
        title = { Text(title, color = c.text, fontSize = 18.sp) },
        text = { Text(body, color = c.textDim, fontSize = 14.sp, lineHeight = 20.sp) },
        confirmButton = {
            TextButton(onClick = { onClose(); onConfirm() }) { Text(action, color = if (destructive) c.error else c.turquoise, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel), color = c.text) } },
    )
}
