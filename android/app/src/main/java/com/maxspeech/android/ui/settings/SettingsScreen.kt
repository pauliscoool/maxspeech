package com.maxspeech.android.ui.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.MaxSpeechApp
import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.LocalModels
import com.maxspeech.android.data.Opt
import com.maxspeech.android.data.PlanTier
import com.maxspeech.android.data.SttLanguages
import com.maxspeech.android.data.UiTheme
import com.maxspeech.android.ui.AppViewModel
import com.maxspeech.android.ui.UiState
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.SlideNav
import com.maxspeech.android.ui.components.SubPage
import com.maxspeech.android.ui.plan.UsageCard
import com.maxspeech.android.ui.theme.ACCENTS
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop

enum class SettingsPage {
    Main, Account, Language, Appearance, General, Dictation, SpeechLanguages, Mic, MicLook, Sound, Fast, Privacy, Permissions;

    val parent: SettingsPage get() = if (this == MicLook) Mic else Main
    val depth: Int get() = when (this) {
        Main -> 0
        MicLook -> 2
        else -> 1
    }
}

@Composable
fun SettingsScreen(
    vm: AppViewModel,
    state: UiState,
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    a11yOn: Boolean,
    overlayOn: Boolean,
    onOpenPlan: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenA11ySettings: () -> Unit,
) {
    val settings = state.settings
    val back = { onPage(page.parent) }
    val set: (Opt, String) -> Unit = { opt, value -> vm.setOpt(opt, value) }
    SlideNav(page, { it.depth }, { it.parent }, back) { shown ->
        when (shown) {
            SettingsPage.Main -> MainPage(state, a11yOn && overlayOn, onPage)
            SettingsPage.Account -> AccountPage(state, back, onOpenPlan, vm::signOut)
            SettingsPage.Language -> AppLanguagePage(back)
            SettingsPage.Appearance -> AppearancePage(settings, back, vm::setTheme, set)
            SettingsPage.General -> GeneralPage(settings, back, set, vm::resetSettings)
            SettingsPage.Dictation -> DictationPage(state, back, vm, set)
            SettingsPage.SpeechLanguages -> SpeechLanguagesPage(state, back, vm)
            SettingsPage.Mic -> MicPage(
                settings, settings.overlayEnabled && overlayOn, back,
                onShow = {
                    vm.toggle("overlay", it)
                    if (it && !overlayOn) onOpenOverlaySettings()
                },
                onLook = { onPage(SettingsPage.MicLook) },
                onReset = vm::resetOverlayPosition,
                set,
            )
            SettingsPage.MicLook -> MicLookScreen(
                settings = settings,
                onBack = back,
                onSize = vm::setOverlaySize,
                onAlpha = vm::setOverlayAlpha,
                onWave = vm::setOverlayWaveScale,
                onColor = vm::setOverlayMicColor,
                onStyle = vm::setOverlayStyle,
            )
            SettingsPage.Sound -> SoundPage(settings, back, vm, set)
            SettingsPage.Fast -> FastPage(state, back, vm, set)
            SettingsPage.Privacy -> PrivacyPage(state, back, vm, set)
            SettingsPage.Permissions -> PermissionsPage(a11yOn, overlayOn, back, onOpenOverlaySettings, onOpenA11ySettings)
        }
    }
}

@Composable
private fun MainPage(state: UiState, ready: Boolean, onOpen: (SettingsPage) -> Unit) {
    val c = LocalMsColors.current
    val ctx = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    var seen by rememberSaveable { mutableStateOf(false) }
    val play = remember { !seen }
    LaunchedEffect(Unit) { seen = true }
    val picked = remember { AppLocale.picked(ctx) }
    var index = 0

    @Composable
    fun row(page: SettingsPage, icon: Ico, title: Int, subtitle: String, alert: Boolean = false) {
        // Icons play one after the other down the list, the first time it opens.
        val delay = if (play) 150 + minOf(index++, 8) * 60 else -1
        MenuRow(icon, stringResource(title), subtitle, delay, if (alert) c.orange else c.turquoise) { onOpen(page) }
    }
    Column(
        Modifier.fillMaxSize().msBackdrop(c).statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.tab_settings), style = DisplayLarge, color = c.text)
        Card {
            row(
                SettingsPage.Account, Ico.User, R.string.set_account,
                state.user?.username?.ifBlank { null } ?: stringResource(R.string.set_account_sub),
            )
        }
        Card {
            row(
                SettingsPage.Language, Ico.Globe, R.string.set_language,
                AppLocale.ALL.firstOrNull { it.first == picked }?.second ?: stringResource(R.string.set_language_phone),
            )
            row(SettingsPage.Appearance, Ico.Palette, R.string.set_appearance, stringResource(R.string.set_appearance_sub))
            row(SettingsPage.General, Ico.Sliders, R.string.set_general, stringResource(R.string.set_general_sub))
        }
        Card {
            row(SettingsPage.Dictation, Ico.Voice, R.string.set_dictation, stringResource(R.string.set_dictation_sub))
            row(
                SettingsPage.SpeechLanguages, Ico.Languages, R.string.set_speech_languages,
                SttLanguages.ALL.filter { it.code in state.settings.languages }.joinToString(", ") { SttLanguages.nameIn(locale, it) },
            )
            row(SettingsPage.Fast, Ico.Bolt, R.string.set_fast, stringResource(R.string.set_fast_sub))
        }
        Card {
            row(SettingsPage.Mic, Ico.Mic, R.string.set_mic, stringResource(R.string.set_mic_sub))
            row(SettingsPage.Sound, Ico.Sound, R.string.set_sound, stringResource(R.string.set_sound_sub))
        }
        Card {
            row(SettingsPage.Privacy, Ico.Shield, R.string.set_privacy, stringResource(R.string.set_privacy_sub))
            row(
                SettingsPage.Permissions, Ico.Access, R.string.set_permissions,
                stringResource(if (ready) R.string.set_permissions_ready else R.string.set_permissions_needed),
                alert = !ready,
            )
        }
    }
}

@Composable
private fun Page(title: Int, onBack: () -> Unit, subtitle: String = "", content: @Composable ColumnScope.() -> Unit) {
    SubPage(stringResource(title), subtitle, onBack, Modifier.verticalScroll(rememberScrollState())) {
        content()
        Spacer(Modifier.height(120.dp))
    }
}

@Composable
private fun AccountPage(state: UiState, onBack: () -> Unit, onOpenPlan: () -> Unit, onSignOut: () -> Unit) {
    val c = LocalMsColors.current
    var confirm by remember { mutableStateOf(false) }
    Page(R.string.set_account, onBack) {
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(state.user?.username.orEmpty(), color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(state.user?.email.orEmpty(), color = c.textDim, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        UsageCard(state.plan, onClick = onOpenPlan)
        Spacer(Modifier.height(28.dp))
        Card {
            MenuRow(
                Ico.LogOut,
                stringResource(if (state.authBusy) R.string.account_logging_out else R.string.account_logout),
                stringResource(R.string.account_logout_body),
                tint = c.error, arrow = false, enabled = !state.authBusy, onClick = { confirm = true },
            )
        }
    }
    if (confirm) {
        ConfirmDialog(
            stringResource(R.string.logout_title), stringResource(R.string.account_logout_body),
            stringResource(R.string.account_logout), onSignOut,
        ) { confirm = false }
    }
}

@Composable
private fun AppearancePage(settings: AppSettings, onBack: () -> Unit, onTheme: (UiTheme) -> Unit, set: (Opt, String) -> Unit) {
    val c = LocalMsColors.current
    Page(R.string.set_appearance, onBack) {
        Section(stringResource(R.string.look_theme))
        ThemeCard(settings, onTheme, set)
        Section(stringResource(R.string.accent_title))
        AccentCard(settings, set)
        Section(stringResource(R.string.text_size))
        Card {
            OptChoice(settings, Opt.TextSize, "", values = listOf("small", "normal", "large", "xlarge"), label = {
                stringResource(
                    when (it) {
                        "small" -> R.string.size_small
                        "large" -> R.string.size_large
                        "xlarge" -> R.string.size_xlarge
                        else -> R.string.size_normal
                    },
                )
            }, onSet = set)
        }
        Section(stringResource(R.string.motion_title))
        Card {
            OptToggle(settings, Opt.PageMotion, stringResource(R.string.motion_pages), stringResource(R.string.motion_pages_sub), onSet = set)
            OptToggle(settings, Opt.IconMotion, stringResource(R.string.motion_icons), stringResource(R.string.motion_icons_sub), onSet = set)
        }
    }
}

@Composable
private fun GeneralPage(settings: AppSettings, onBack: () -> Unit, set: (Opt, String) -> Unit, onReset: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Page(R.string.set_general, onBack) {
        Card {
            OptChoice(settings, Opt.StartPage, stringResource(R.string.general_start), label = {
                stringResource(
                    when (it) {
                        "scratchpad" -> R.string.tool_scratchpad
                        "insights" -> R.string.tool_insights
                        "style" -> R.string.tab_style
                        else -> R.string.tab_home
                    },
                )
            }, onSet = set)
            OptChoice(settings, Opt.TimeFormat, stringResource(R.string.general_time), label = {
                stringResource(
                    when (it) {
                        "12" -> R.string.time_12
                        "24" -> R.string.time_24
                        else -> R.string.time_auto
                    },
                )
            }, onSet = set)
            OptToggle(settings, Opt.AutoSlides, stringResource(R.string.general_slides), stringResource(R.string.general_slides_sub), onSet = set)
            OptToggle(settings, Opt.AutoUpdate, stringResource(R.string.general_updates), stringResource(R.string.general_updates_sub), onSet = set)
        }
        Spacer(Modifier.height(28.dp))
        Card {
            MenuRow(
                Ico.Reset, stringResource(R.string.general_reset), stringResource(R.string.general_reset_sub),
                tint = LocalMsColors.current.error, arrow = false,
            ) { confirm = true }
        }
    }
    if (confirm) {
        ConfirmDialog(
            stringResource(R.string.general_reset_title), stringResource(R.string.general_reset_sub),
            stringResource(R.string.general_reset_do), onReset,
        ) { confirm = false }
    }
}

@Composable
private fun DictationPage(state: UiState, onBack: () -> Unit, vm: AppViewModel, set: (Opt, String) -> Unit) {
    val settings = state.settings
    Page(R.string.set_dictation, onBack) {
        Card {
            ToggleRow(stringResource(R.string.clean_title), stringResource(R.string.clean_sub), settings.aiEnhance) { vm.toggle("enhance", it) }
            if (settings.aiEnhance) {
                CleanupLevels(settings.cleanupLevel) { vm.setCleanupLevel(it) }
            }
            OptToggle(settings, Opt.VoiceCommands, stringResource(R.string.dict_commands), stringResource(R.string.dict_commands_sub), onSet = set)
        }
        Section(stringResource(R.string.dict_recording))
        Card {
            OptChoice(settings, Opt.SilenceStop, stringResource(R.string.dict_silence), stringResource(R.string.dict_silence_sub), label = {
                if (it == "off") stringResource(R.string.off) else stringResource(R.string.seconds, it)
            }, onSet = set)
            OptChoice(
                settings, Opt.TakeLimit, stringResource(R.string.dict_limit),
                stringResource(R.string.dict_limit_sub, state.plan.tier.maxTakeMs(local = false) / 60_000),
                label = { if (it == "plan") stringResource(R.string.dict_limit_plan) else stringResource(R.string.minutes, it) },
                onSet = set,
            )
        }
        Section(stringResource(R.string.dict_result))
        Card {
            OptToggle(settings, Opt.FinalPeriod, stringResource(R.string.dict_period), stringResource(R.string.dict_period_sub), onSet = set)
            OptToggle(settings, Opt.AfterSpace, stringResource(R.string.dict_space), stringResource(R.string.dict_space_sub), onSet = set)
            OptToggle(settings, Opt.AlsoCopy, stringResource(R.string.dict_copy), stringResource(R.string.dict_copy_sub), onSet = set)
        }
    }
}

@Composable
private fun SpeechLanguagesPage(state: UiState, onBack: () -> Unit, vm: AppViewModel) {
    SubPage(stringResource(R.string.set_speech_languages), "", onBack) { SpeechLanguageList(state, vm) }
}

/** The dictation language picker, also used by the first setup, which puts its own [title] on top. */
@Composable
internal fun SpeechLanguageList(
    state: UiState,
    vm: AppViewModel,
    onPick: (String) -> Unit = { vm.toggleLanguage(it) },
    title: @Composable ColumnScope.() -> Unit = {},
) {
    val allowed = SttLanguages.multilingualAllowed(state.plan.tier)
    val multi = allowed && state.settings.multilingual
    val locale = LocalConfiguration.current.locales[0]
    val chosen = state.settings.languages
    // Your languages first, but only as the page opens: rows must not jump away under the finger.
    val rows = remember(locale) {
        SttLanguages.ALL.map { LanguageRow(it.code, SttLanguages.nameIn(locale, it), it.label) }.sortedByDescending { it.code in chosen }
    }
    LanguageList(
        rows = rows,
        selected = { it in chosen },
        enabled = { !multi || it in chosen || chosen.size < SttLanguages.MAX },
        onPick = onPick,
    ) {
        title()
        Card {
            ToggleRow(
                stringResource(R.string.lang_multi),
                stringResource(if (allowed) R.string.lang_multi_sub else R.string.lang_multi_locked),
                multi, allowed,
            ) { vm.toggle("multi", it) }
        }
        Section(stringResource(if (multi) R.string.lang_many else R.string.lang_one))
        Text(
            stringResource(if (multi) R.string.lang_many_sub else R.string.lang_one_sub),
            color = LocalMsColors.current.textDim, fontSize = 13.sp,
        )
    }
}

@Composable
private fun AppLanguagePage(onBack: () -> Unit) {
    val activity = LocalContext.current as? Activity ?: return
    val locale = LocalConfiguration.current.locales[0]
    val phone = stringResource(R.string.set_language_phone)
    val picked = remember(locale) { AppLocale.picked(activity) }
    val rows = remember(locale) {
        listOf(LanguageRow("", phone, "")) + AppLocale.ALL.map { (code, own) ->
            LanguageRow(code, own, SttLanguages.ALL.first { it.code == code }.let { SttLanguages.nameIn(locale, it) })
        }
    }
    SubPage(stringResource(R.string.set_language), stringResource(R.string.set_language_sub), onBack) {
        LanguageList(rows, selected = { it == picked }, enabled = { true }, onPick = { AppLocale.set(activity, it) }, showHint = true)
    }
}

@Composable
private fun MicPage(
    settings: AppSettings,
    shown: Boolean,
    onBack: () -> Unit,
    onShow: (Boolean) -> Unit,
    onLook: () -> Unit,
    onReset: () -> Unit,
    set: (Opt, String) -> Unit,
) {
    Page(R.string.set_mic, onBack) {
        Card {
            ToggleRow(stringResource(R.string.mic_show), stringResource(R.string.mic_show_sub), shown, onChange = onShow)
            OptChoice(settings, Opt.Snooze, stringResource(R.string.mic_snooze), stringResource(R.string.mic_snooze_sub), label = {
                stringResource(R.string.minutes, it)
            }, onSet = set)
        }
        Spacer(Modifier.height(14.dp))
        Card {
            MenuRow(Ico.Palette, stringResource(R.string.look_title), stringResource(R.string.mic_look_sub), onClick = onLook)
            MenuRow(Ico.Reset, stringResource(R.string.mic_reset), stringResource(R.string.mic_reset_sub), arrow = false, onClick = onReset)
        }
    }
}

@Composable
private fun SoundPage(settings: AppSettings, onBack: () -> Unit, vm: AppViewModel, set: (Opt, String) -> Unit) {
    val c = LocalMsColors.current
    Page(R.string.set_sound, onBack) {
        Card {
            ToggleRow(stringResource(R.string.sound_title), stringResource(R.string.sound_sub), settings.soundCue) { vm.toggle("sound", it) }
            if (settings.soundCue) {
                val volume = stringResource(R.string.sound_volume)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(volume, color = c.text, fontSize = 16.sp)
                    Slider(
                        value = settings.soundVolume,
                        onValueChange = vm::setSoundVolume,
                        onValueChangeFinished = vm::previewSound,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = volume },
                        colors = SliderDefaults.colors(thumbColor = c.turquoise, activeTrackColor = c.turquoise),
                    )
                    Text("${(settings.soundVolume * 100).toInt()}%", color = c.textDim, fontSize = 13.sp, modifier = Modifier.widthIn(min = 36.dp))
                }
                OptChoice(settings, Opt.SoundWhen, stringResource(R.string.sound_when), label = {
                    stringResource(
                        when (it) {
                            "start" -> R.string.sound_start
                            "stop" -> R.string.sound_stop
                            else -> R.string.sound_both
                        },
                    )
                }, onSet = set)
            }
        }
        Spacer(Modifier.height(14.dp))
        Card {
            ToggleRow(stringResource(R.string.haptic_title), stringResource(R.string.haptic_sub), settings.haptics) { vm.toggle("haptics", it) }
            if (settings.haptics) {
                OptChoice(settings, Opt.HapticStrength, stringResource(R.string.haptic_strength), label = {
                    stringResource(
                        when (it) {
                            "medium" -> R.string.haptic_medium
                            "strong" -> R.string.haptic_strong
                            else -> R.string.haptic_light
                        },
                    )
                }, onSet = set)
            }
        }
    }
}

/** On-device speech: size before download, progress, delete. The cloud stays the fallback. */
@Composable
private fun FastPage(state: UiState, onBack: () -> Unit, vm: AppViewModel, set: (Opt, String) -> Unit) {
    val c = LocalMsColors.current
    val ctx = LocalContext.current
    val settings = state.settings
    val paid = state.plan.tier.fastSpeech
    val st by LocalModels.state.collectAsState()
    LaunchedEffect(Unit) { LocalModels.refresh(ctx) }
    val mb = { b: Long -> "${b / 1_000_000} MB" }
    val total = LocalModels.totalBytes
    val usable = paid && st.installed
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDownload by remember { mutableStateOf(false) }
    Page(R.string.set_fast, onBack) {
        Card {
            ToggleRow(
                stringResource(R.string.fast_use),
                stringResource(
                    when {
                        !paid -> R.string.fast_locked
                        st.installed -> R.string.fast_ready
                        else -> R.string.fast_missing
                    },
                ),
                usable && settings.useLocalModel,
                enabled = usable,
            ) { vm.toggle("local", it) }
            OptToggle(settings, Opt.OfflineAuto, stringResource(R.string.fast_offline), stringResource(R.string.fast_offline_sub), usable, set)
            OptToggle(settings, Opt.WifiOnly, stringResource(R.string.fast_wifi), stringResource(R.string.fast_wifi_sub), paid, set)
        }
        Spacer(Modifier.height(14.dp))
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.fast_files, mb(total)), color = c.text, fontSize = 16.sp)
                Text(
                    stringResource(R.string.fast_body), color = c.textDim, fontSize = 13.sp, lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (st.downloading) {
                    LinearProgressIndicator(
                        progress = { (st.done.toFloat() / total).coerceIn(0f, 1f) },
                        color = c.turquoise,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                    Text("${mb(st.done)} / ${mb(total)}", color = c.textDim, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
                st.error?.let { Text(it, color = c.orange, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
            when {
                st.downloading -> MenuRow(Ico.Close, stringResource(R.string.cancel), "${mb(st.done)} / ${mb(total)}", arrow = false) { LocalModels.cancel() }
                st.installed -> MenuRow(Ico.Trash, stringResource(R.string.fast_delete, mb(total)), stringResource(R.string.fast_delete_sub), tint = c.error, arrow = false) { confirmDelete = true }
                paid -> MenuRow(
                    Ico.Download,
                    if (st.installedBytes > 0) stringResource(R.string.fast_resume, mb(total - st.installedBytes)) else stringResource(R.string.fast_download, mb(total)),
                    stringResource(R.string.set_fast_sub),
                    arrow = false,
                ) { confirmDownload = true }
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            stringResource(R.string.fast_delete_title), stringResource(R.string.fast_delete_body, mb(total)), stringResource(R.string.delete),
            onConfirm = {
                vm.toggle("local", false)
                LocalModels.delete(ctx)
            },
        ) { confirmDelete = false }
    }
    if (confirmDownload) {
        val left = mb(total - st.installedBytes)
        ConfirmDialog(
            stringResource(R.string.fast_download_title), stringResource(R.string.fast_download_body, left), stringResource(R.string.fast_download, left),
            onConfirm = { LocalModels.download(ctx, MaxSpeechApp.instance.appScope, settings.isOn(Opt.WifiOnly)) },
            destructive = false,
        ) { confirmDownload = false }
    }
}

@Composable
private fun PrivacyPage(state: UiState, onBack: () -> Unit, vm: AppViewModel, set: (Opt, String) -> Unit) {
    val settings = state.settings
    var keepDays by remember { mutableStateOf<String?>(null) }
    var clear by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let(vm::exportHistory) }
    Page(R.string.set_privacy, onBack) {
        Section(stringResource(R.string.privacy_history))
        Card {
            OptToggle(settings, Opt.SaveHistory, stringResource(R.string.privacy_save), stringResource(R.string.privacy_save_sub), onSet = set)
            OptChoice(settings, Opt.KeepHistory, stringResource(R.string.privacy_keep), label = {
                if (it == "forever") stringResource(R.string.keep_forever) else stringResource(R.string.days, it)
            }, onSet = { opt, value -> if (value == "forever" || value == settings[opt]) set(opt, value) else keepDays = value })
            OptToggle(settings, Opt.KeepAudio, stringResource(R.string.privacy_audio), stringResource(R.string.privacy_audio_sub), onSet = set)
            OptToggle(
                settings, Opt.SyncHistory, stringResource(R.string.privacy_sync), stringResource(R.string.privacy_sync_sub),
                enabled = state.plan.tier == PlanTier.Max, onSet = set,
            )
            OptToggle(settings, Opt.BlockShots, stringResource(R.string.privacy_shots), stringResource(R.string.privacy_shots_sub), onSet = set)
        }
        Section(stringResource(R.string.privacy_data))
        Card {
            MenuRow(Ico.Share, stringResource(R.string.privacy_export), stringResource(R.string.privacy_export_sub), arrow = false) {
                save.launch("maxspeech-history.txt")
            }
            MenuRow(
                Ico.Trash, stringResource(R.string.privacy_clear), stringResource(R.string.privacy_clear_sub),
                tint = LocalMsColors.current.error, arrow = false,
            ) { clear = true }
        }
    }
    keepDays?.let { days ->
        ConfirmDialog(
            stringResource(R.string.privacy_keep_title), stringResource(R.string.privacy_keep_body, days), stringResource(R.string.delete),
            onConfirm = { set(Opt.KeepHistory, days) },
        ) { keepDays = null }
    }
    if (clear) {
        ConfirmDialog(
            stringResource(R.string.privacy_clear_title), stringResource(R.string.privacy_clear_body), stringResource(R.string.delete),
            onConfirm = { vm.clearHistory() },
        ) { clear = false }
    }
}

@Composable
private fun PermissionsPage(a11yOn: Boolean, overlayOn: Boolean, onBack: () -> Unit, onOverlay: () -> Unit, onA11y: () -> Unit) {
    val c = LocalMsColors.current
    val ctx = LocalContext.current
    Page(R.string.set_permissions, onBack, stringResource(R.string.perm_body)) {
        Card {
            MicPermissionRows(a11yOn, overlayOn, onOverlay, onA11y)
            MenuRow(Ico.Battery, stringResource(R.string.perm_battery), stringResource(R.string.perm_battery_sub)) {
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
        if (!a11yOn) {
            Text(
                stringResource(R.string.perm_restricted), color = c.textDim, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
internal fun ThemeCard(settings: AppSettings, onTheme: (UiTheme) -> Unit, set: (Opt, String) -> Unit) = Card {
    PickRow {
        PickCard(R.string.theme_dark, R.string.theme_dark_sub, settings.theme == UiTheme.Dark, Modifier.weight(1f)) { onTheme(UiTheme.Dark) }
        PickCard(R.string.theme_gray, R.string.theme_gray_sub, settings.theme == UiTheme.Gray, Modifier.weight(1f)) { onTheme(UiTheme.Gray) }
        PickCard(R.string.theme_light, R.string.theme_light_sub, settings.theme == UiTheme.Light, Modifier.weight(1f)) { onTheme(UiTheme.Light) }
    }
    OptToggle(settings, Opt.AutoTheme, stringResource(R.string.theme_auto), stringResource(R.string.theme_auto_sub), onSet = set)
}

@Composable
internal fun AccentCard(settings: AppSettings, set: (Opt, String) -> Unit) {
    val c = LocalMsColors.current
    val names = listOf(R.string.accent_cyan, R.string.accent_blue, R.string.accent_violet, R.string.accent_green, R.string.accent_pink, R.string.accent_amber)
    val chosen = Opt.Accent.values.indexOf(settings[Opt.Accent])
    Card {
        Text(stringResource(names[chosen]), color = c.text, fontSize = 16.sp, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Opt.Accent.values.forEachIndexed { i, value ->
                val name = stringResource(names[i])
                val shade = ACCENTS.getValue(value).let { if (c.light) it.second else it.first }
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .selectable(i == chosen, role = Role.RadioButton) { set(Opt.Accent, value) }
                        .semantics { contentDescription = name },
                    Alignment.Center,
                ) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(shade)
                            .then(if (i == chosen) Modifier.border(2.dp, c.text, CircleShape) else Modifier),
                        Alignment.Center,
                    ) { if (i == chosen) MsIcon(Ico.Check, c.onAccent, Modifier.size(18.dp), enterDelay = 0) }
                }
            }
        }
    }
}

/** The two switches in Android's settings that the floating mic needs. */
@Composable
internal fun MicPermissionRows(a11yOn: Boolean, overlayOn: Boolean, onOverlay: () -> Unit, onA11y: () -> Unit) {
    val c = LocalMsColors.current

    @Composable
    fun row(icon: Ico, title: Int, on: Boolean, yes: Int, no: Int, open: () -> Unit) = MenuRow(
        icon, stringResource(title), stringResource(if (on) yes else no),
        tint = if (on) c.turquoise else c.orange,
        status = stringResource(if (on) R.string.on else R.string.perm_setup),
        onClick = open,
    )
    row(Ico.Layers, R.string.perm_overlay, overlayOn, R.string.perm_overlay_on, R.string.perm_overlay_off, onOverlay)
    row(Ico.Access, R.string.perm_a11y, a11yOn, R.string.perm_a11y_on, R.string.perm_a11y_off, onA11y)
}

@Composable
internal fun CleanupLevels(level: String, onPick: (String) -> Unit) = PickRow {
    PickCard(R.string.clean_light, R.string.clean_light_sub, level == "light", Modifier.weight(1f)) { onPick("light") }
    PickCard(R.string.clean_medium, R.string.clean_medium_sub, level == "medium", Modifier.weight(1f)) { onPick("medium") }
    PickCard(R.string.clean_high, R.string.clean_high_sub, level == "high", Modifier.weight(1f)) { onPick("high") }
}

/** [PickCard]s next to each other, all as tall as the tallest. Below each other with a large font, or words would break. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PickRow(cards: @Composable RowScope.() -> Unit) {
    val modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).selectableGroup()
    val gap = Arrangement.spacedBy(8.dp)
    if (LocalConfiguration.current.fontScale >= 1.3f) {
        FlowRow(modifier, verticalArrangement = gap, maxItemsInEachRow = 1) { cards() }
    } else {
        Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = gap, content = cards)
    }
}

@Composable
internal fun PickCard(title: Int, desc: Int, on: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val c = LocalMsColors.current
    Column(
        modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(if (on) c.turquoise.copy(alpha = 0.16f) else c.bgSoft)
            .selectable(on, role = Role.RadioButton, onClick = onPick)
            .padding(12.dp),
    ) {
        Text(stringResource(title), color = if (on) c.turquoise else c.text, fontSize = 14.sp)
        Text(stringResource(desc), color = c.textDim, fontSize = 12.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 4.dp))
    }
}
