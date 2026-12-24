package com.maxspeech.android.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.R
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.theme.LocalMsColors

private fun flagRes(code: String): Int? = when (code) {
    "en" -> R.drawable.flag_en
    "es" -> R.drawable.flag_es
    "zh" -> R.drawable.flag_zh
    "hi", "gu", "kn", "mr", "ta", "te" -> R.drawable.flag_hi
    "ar" -> R.drawable.flag_ar
    "fr" -> R.drawable.flag_fr
    "pt" -> R.drawable.flag_pt
    "ru" -> R.drawable.flag_ru
    "de" -> R.drawable.flag_de
    "ja" -> R.drawable.flag_ja
    "ko" -> R.drawable.flag_ko
    "it" -> R.drawable.flag_it
    "tr" -> R.drawable.flag_tr
    "vi" -> R.drawable.flag_vi
    "pl" -> R.drawable.flag_pl
    "uk" -> R.drawable.flag_uk
    "nl" -> R.drawable.flag_nl
    "id" -> R.drawable.flag_id
    "th" -> R.drawable.flag_th
    "bg" -> R.drawable.flag_bg
    "af" -> R.drawable.flag_af
    "zu" -> R.drawable.flag_zu
    "be" -> R.drawable.flag_be
    "bn" -> R.drawable.flag_bn
    "bs" -> R.drawable.flag_bs
    "ca" -> R.drawable.flag_ca
    "zh-hk" -> R.drawable.flag_zh_hk
    "hr" -> R.drawable.flag_hr
    "cs" -> R.drawable.flag_cs
    "da" -> R.drawable.flag_da
    "et" -> R.drawable.flag_et
    "fi" -> R.drawable.flag_fi
    "gl" -> R.drawable.flag_gl
    "el" -> R.drawable.flag_el
    "he" -> R.drawable.flag_he
    "hu" -> R.drawable.flag_hu
    "lv" -> R.drawable.flag_lv
    "lt" -> R.drawable.flag_lt
    "mk" -> R.drawable.flag_mk
    "ms" -> R.drawable.flag_ms
    "no" -> R.drawable.flag_no
    "fa" -> R.drawable.flag_fa
    "ro" -> R.drawable.flag_ro
    "sr" -> R.drawable.flag_sr
    "sk" -> R.drawable.flag_sk
    "sl" -> R.drawable.flag_sl
    "sv" -> R.drawable.flag_sv
    "tl" -> R.drawable.flag_tl
    else -> null
}

/** Drawn flag (vector, see res/drawable/flag_*.xml) of the country the language is named after. */
@Composable
fun LanguageFlag(code: String, modifier: Modifier = Modifier) {
    val res = flagRes(code) ?: return
    Image(
        painterResource(res),
        contentDescription = null,
        modifier = modifier
            .size(width = 27.dp, height = 18.dp)
            .clip(RoundedCornerShape(4.dp))
            .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(4.dp)),
    )
}

data class LanguageRow(val code: String, val name: String, val hint: String)

/** Searchable list of languages with their flags; [header] scrolls away with it. */
@Composable
fun LanguageList(
    rows: List<LanguageRow>,
    selected: (String) -> Boolean,
    enabled: (String) -> Boolean,
    onPick: (String) -> Unit,
    showHint: Boolean = false,
    search: Boolean = true,
    header: @Composable ColumnScope.() -> Unit = {},
) {
    val c = LocalMsColors.current
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(rows, query) {
        val q = query.trim()
        rows.filter { it.name.contains(q, ignoreCase = true) || it.hint.contains(q, ignoreCase = true) }
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 120.dp)) {
        item("header") {
            Column(Modifier.padding(bottom = 10.dp)) {
                header()
                if (search) OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.lang_search), color = c.textDim) },
                    leadingIcon = { MsIcon(Ico.Search, c.textDim, active = query.isNotEmpty()) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.turquoise,
                        unfocusedBorderColor = c.hairline,
                        cursorColor = c.turquoise,
                        focusedTextColor = c.text,
                        unfocusedTextColor = c.text,
                        focusedContainerColor = c.surface,
                        unfocusedContainerColor = c.surface,
                    ),
                )
            }
        }
        items(found, key = { it.code }) { lang ->
            val on = selected(lang.code)
            val free = enabled(lang.code)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (on) c.turquoise.copy(alpha = 0.14f) else Color.Transparent)
                    .selectable(on, enabled = free, role = Role.RadioButton) { onPick(lang.code) }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (lang.code.isEmpty()) MsIcon(Ico.Globe, c.textDim, Modifier.size(27.dp, 20.dp)) else LanguageFlag(lang.code)
                Column(Modifier.weight(1f)) {
                    Text(
                        lang.name,
                        color = if (on) c.turquoise else if (free) c.text else c.textDim,
                        fontSize = 16.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    if (showHint && lang.hint.isNotEmpty() && lang.hint != lang.name) Text(lang.hint, color = c.textDim, fontSize = 13.sp)
                }
                if (on) MsIcon(Ico.Check, c.turquoise, Modifier.size(20.dp), enterDelay = 0)
            }
        }
        if (found.isEmpty()) item("none") {
            Text(stringResource(R.string.lang_none), color = c.textDim, fontSize = 14.sp, modifier = Modifier.padding(14.dp))
        }
    }
}
