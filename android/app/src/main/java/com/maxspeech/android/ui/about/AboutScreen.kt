package com.maxspeech.android.ui.about

import com.maxspeech.android.R
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.pressable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.ui.components.GlassSurface
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop
import com.maxspeech.android.ui.theme.TitleSmall

@Composable
fun AboutScreen() {
    val c = LocalMsColors.current
    val ctx = LocalContext.current
    fun open(url: String) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    Column(
        Modifier
            .fillMaxSize()
            .msBackdrop(c)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 120.dp),
    ) {
        Text(stringResource(R.string.tab_about), style = DisplayLarge, color = c.text)
        Text(
            stringResource(R.string.about_body),
            color = c.textDim,
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
        )

        Text(stringResource(R.string.about_section), style = TitleSmall, color = c.textDim, modifier = Modifier.padding(bottom = 8.dp))
        GlassSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp)) {
                UpdateCheckRow()
                AboutRow(Ico.Globe, stringResource(R.string.about_website), "maxspeech.maximus-dev.com") {
                    open("https://maxspeech.maximus-dev.com")
                }
                AboutRow(Ico.Phone, stringResource(R.string.about_install), stringResource(R.string.about_install_sub)) {
                    open("https://maxspeech.maximus-dev.com/android")
                }
                AboutRow(Ico.Monitor, stringResource(R.string.about_desktop), stringResource(R.string.about_desktop_sub)) {
                    open("https://maxspeech.maximus-dev.com")
                }
                AboutRow(Ico.File, stringResource(R.string.about_terms), stringResource(R.string.about_terms_sub)) {
                    open("https://maxspeech.maximus-dev.com/terms")
                }
                AboutRow(Ico.Shield, stringResource(R.string.about_privacy), stringResource(R.string.about_privacy_sub)) {
                    open("https://maxspeech.maximus-dev.com/privacy")
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        Text(stringResource(R.string.about_notes), style = TitleSmall, color = c.textDim, modifier = Modifier.padding(bottom = 8.dp))
        GlassSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    stringResource(R.string.about_notes_body),
                    color = c.textDim,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
private fun AboutRow(icon: Ico, title: String, subtitle: String, onClick: () -> Unit) {
    val c = LocalMsColors.current
    val press = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .pressable(press, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        MsIcon(icon, c.text, press = press)
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 15.sp)
            Text(subtitle, color = c.textDim, fontSize = 12.sp)
        }
        MsIcon(Ico.Link, c.turquoise, Modifier.size(18.dp), stringResource(R.string.open), press)
    }
}
