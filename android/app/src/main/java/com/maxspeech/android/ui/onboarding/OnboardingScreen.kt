@file:OptIn(ExperimentalComposeUiApi::class)

package com.maxspeech.android.ui.onboarding

import android.app.Activity
import android.content.res.Resources
import android.util.Log
import android.view.autofill.AutofillManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillNode
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAutofill
import androidx.compose.ui.platform.LocalAutofillTree
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.FirstRun
import com.maxspeech.android.data.OverlayStyle
import com.maxspeech.android.data.SttLanguages
import com.maxspeech.android.data.StyleGroupId
import com.maxspeech.android.data.StyleGroups
import com.maxspeech.android.pipeline.AudioCapture
import com.maxspeech.android.pipeline.DictationPhase
import com.maxspeech.android.pipeline.DictationUi
import com.maxspeech.android.ui.AppViewModel
import com.maxspeech.android.ui.UiState
import com.maxspeech.android.ui.components.DictateFab
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.MsIconButton
import com.maxspeech.android.ui.components.MsSpinner
import com.maxspeech.android.ui.components.PageEnterSpec
import com.maxspeech.android.ui.components.PageSlide
import com.maxspeech.android.ui.components.WindowsWaveform
import com.maxspeech.android.ui.settings.AccentCard
import com.maxspeech.android.ui.settings.Card
import com.maxspeech.android.ui.settings.ChoiceRow
import com.maxspeech.android.ui.settings.CleanupLevels
import com.maxspeech.android.ui.settings.LanguageList
import com.maxspeech.android.ui.settings.LanguageRow
import com.maxspeech.android.ui.settings.MicPermissionRows
import com.maxspeech.android.ui.settings.PickCard
import com.maxspeech.android.ui.settings.PickRow
import com.maxspeech.android.ui.settings.Section
import com.maxspeech.android.ui.settings.SpeechLanguageList
import com.maxspeech.android.ui.settings.ThemeCard
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.tools.rememberOwnTake
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class AuthMode { SignIn, SignUp, Forgot }

private const val PasswordRevealSeconds = 20

private enum class Step { Welcome, Account, Speech, Mic, Text, Look, Button, Try, Done }

/** The first setup: one decision per screen, everything already has a good default. */
@Composable
fun OnboardingScreen(
    vm: AppViewModel,
    state: UiState,
    authed: Boolean,
    micOn: Boolean,
    overlayOn: Boolean,
    a11yOn: Boolean,
    onMic: () -> Unit,
    onOverlay: () -> Unit,
    onA11y: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val settings = state.settings
    // Set up before and only signed out: ask for the account and nothing else.
    val first = if (settings.onboarded) Step.Account else Step.Welcome
    var step by rememberSaveable { mutableStateOf(first) }
    var languageTouched by rememberSaveable { mutableStateOf(false) }
    var speechTouched by rememberSaveable { mutableStateOf(settings.returning) }

    LaunchedEffect(authed) {
        if (authed && step == Step.Account) {
            runCatching { context.getSystemService(AutofillManager::class.java)?.commit() }
            step = Step.Speech
        }
        if (!authed && step > Step.Account) step = Step.Account
    }

    val shown = shownLanguage()
    fun setLanguage(code: String) {
        languageTouched = true
        if (code != shown) (context as? Activity)?.let { AppLocale.set(it, code) }
    }
    val answer by vm.webLanguage.collectAsStateWithLifecycle()
    LaunchedEffect(answer) {
        val phone = Resources.getSystem().configuration.locales[0].toLanguageTag()
        FirstRun.suggest(phone, answer, moved = languageTouched || step != Step.Welcome)?.let(::setLanguage)
    }
    val speechTag = AppLocale.picked(context).ifEmpty { LocalConfiguration.current.locales[0].toLanguageTag() }

    fun after(s: Step) = if (s == Step.Welcome && authed) Step.Speech else Step.entries[s.ordinal + 1]
    fun before(s: Step) = if (s == Step.Speech) Step.Welcome else Step.entries[maxOf(s.ordinal - 1, 0)]
    val scope = rememberCoroutineScope()
    fun next() {
        val speech = if (step == Step.Welcome && !speechTouched) FirstRun.speechFor(speechTag) else null
        // Fixed now, so a double tap cannot skip a step.
        val target = after(step)
        languageTouched = true
        scope.launch {
            speech?.let { vm.preselectSpeech(it) }
            step = target
        }
    }

    BackHandler(step != first) { step = before(step) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        TopRow(
            step = step,
            onBack = if (step == first) null else ({ step = before(step) }),
            onLater = if (step == Step.Button && !(overlayOn && a11yOn)) ::next else null,
        )
        PageSlide(step, Modifier.weight(1f).fillMaxWidth()) { page ->
            when (page) {
                // Back to the top, where the picked language now is.
                Step.Welcome -> key(shown) { LanguageStep(shown, ::setLanguage) }
                Step.Account -> AccountStep(vm, state)
                Step.Speech -> Column(Modifier.padding(horizontal = 20.dp)) {
                    SpeechLanguageList(state, vm, onPick = { speechTouched = true; vm.toggleLanguage(it) }) {
                        Title(stringResource(R.string.set_speech_languages), stringResource(R.string.onb_speech_body))
                    }
                }
                Step.Mic -> MicStep(micOn)
                Step.Text -> TextStep(vm, settings)
                Step.Look -> Page(stringResource(R.string.set_appearance), stringResource(R.string.onb_later)) {
                    ThemeCard(settings, { vm.setTheme(it) }) { opt, value -> vm.setOpt(opt, value) }
                    Section(stringResource(R.string.accent_title))
                    AccentCard(settings) { opt, value -> vm.setOpt(opt, value) }
                }
                Step.Button -> ButtonStep(vm, settings, a11yOn, overlayOn, onOverlay, onA11y)
                Step.Try -> TryStep(vm, state.dictation)
                Step.Done -> DoneStep()
            }
        }
        when (step) {
            Step.Account -> Unit
            Step.Mic -> MainButton(R.string.auth_continue, if (micOn) ::next else onMic)
            Step.Button -> when {
                !overlayOn -> MainButton(R.string.perm_setup, onOverlay)
                !a11yOn -> MainButton(R.string.perm_setup, onA11y)
                else -> MainButton(R.string.auth_continue, ::next)
            }
            Step.Done -> MainButton(R.string.onb_finish, onDone)
            else -> MainButton(R.string.auth_continue, ::next)
        }
    }
}

/** The app language on screen: the picked one, or the phone's when we have it. */
@Composable
private fun shownLanguage(): String = AppLocale.picked(LocalContext.current)
    .ifEmpty { AppLocale.codeOf(LocalConfiguration.current.locales[0].toLanguageTag()) }
    .ifEmpty { "en" }

@Composable
private fun TopRow(step: Step, onBack: (() -> Unit)?, onLater: (() -> Unit)?) {
    val c = LocalMsColors.current
    val label = stringResource(R.string.onb_step, "${step.ordinal + 1}", "${Step.entries.size}")
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp)) {
        onBack?.let { MsIconButton(Ico.Back, stringResource(R.string.back), it, Modifier.align(Alignment.CenterStart).size(48.dp)) }
        Row(
            Modifier.align(Alignment.Center).clearAndSetSemantics {
                contentDescription = label
                liveRegion = LiveRegionMode.Polite
            },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Step.entries.forEach {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (it <= step) c.turquoise else c.textDim.copy(alpha = 0.3f)))
            }
        }
        onLater?.let {
            TextButton(it, Modifier.align(Alignment.CenterEnd).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.update_later), color = c.textDim, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun MainButton(label: Int, onClick: () -> Unit) {
    val c = LocalMsColors.current
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 52.dp),
        shape = RoundedCornerShape(28.dp),
        colors = ButtonDefaults.buttonColors(containerColor = c.turquoise, contentColor = c.onAccent),
    ) { Text(stringResource(label), fontSize = 16.sp, textAlign = TextAlign.Center) }
}

@Composable
private fun Title(title: String, body: String) {
    val c = LocalMsColors.current
    Text(title, style = DisplayLarge, color = c.text, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
    Text(body, color = c.textDim, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp, bottom = 18.dp))
}

@Composable
private fun Page(title: String, body: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
        Title(title, body)
        content()
    }
}

@Composable
private fun Logo() = Image(
    painter = painterResource(R.drawable.ms_logo),
    contentDescription = null,
    contentScale = ContentScale.Fit,
    modifier = Modifier.padding(bottom = 12.dp).size(64.dp).clip(RoundedCornerShape(16.dp)),
)

@Composable
private fun LanguageStep(shown: String, onPick: (String) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val rows = remember(shown, locale) {
        AppLocale.ALL.sortedByDescending { it.first == shown }.map { (code, own) ->
            LanguageRow(code, own, SttLanguages.nameIn(locale, SttLanguages.ALL.first { it.code == code }))
        }
    }
    Column(Modifier.padding(horizontal = 20.dp)) {
        LanguageList(rows, selected = { it == shown }, enabled = { true }, onPick = onPick, showHint = true, search = false) {
            Logo()
            Title(stringResource(R.string.onb_language_title), stringResource(R.string.onb_language_body))
        }
    }
}

@Composable
private fun AccountStep(vm: AppViewModel, state: UiState) {
    var mode by rememberSaveable { mutableStateOf(AuthMode.SignIn) }
    var email by rememberSaveable { mutableStateOf("") }
    // Not saved: a password must never reach the system's saved state.
    var password by remember { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.authInfo) { if (state.authInfo != null) mode = AuthMode.SignIn }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Logo()
        AnimatedContent(targetState = mode, transitionSpec = { PageEnterSpec }, label = "auth") { shown ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AuthStep(
                    mode = shown,
                    busy = state.authBusy,
                    error = state.authError,
                    info = state.authInfo,
                    email = email,
                    password = password,
                    username = username,
                    onEmail = { email = it },
                    onPassword = { password = it },
                    onUsername = { username = it },
                    onSignIn = { vm.signIn(email, password) },
                    onSignUp = { vm.signUp(email, password, username) },
                    onForgot = { vm.resetPassword(email) },
                    onMode = {
                        vm.clearAuthFlash()
                        mode = it
                    },
                )
            }
        }
    }
}

/** Asks for the microphone, then listens at once so people see their own voice move. Nothing is kept or sent. */
@Composable
private fun MicStep(micOn: Boolean) {
    val c = LocalMsColors.current
    var levels by remember { mutableStateOf(listOf(0.12f)) }
    var heard by rememberSaveable { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (micOn) LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val audio = AudioCapture()
            try {
                audio.start(onPcm = {}, onLevel = {
                    levels = it.toList()
                    if (audio.heardVoice) heard = true
                    problem = if (audio.micSilent) R.string.err_silent_mic else null
                })
            } catch (e: IOException) {
                Log.w("MaxSpeech", "Microphone test failed", e)
                problem = R.string.err_mic_failed
            }
        }
    }
    Page(stringResource(R.string.auth_mic_title), stringResource(R.string.auth_mic_body)) {
        if (!micOn) {
            Text(stringResource(R.string.auth_open_hint), color = c.textDim, fontSize = 14.sp)
            return@Page
        }
        Card {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                WindowsWaveform(levels, barCount = 12, maxBarHeight = 64.dp, barWidth = 7.dp, barGap = 6.dp)
                Text(
                    stringResource(problem ?: if (heard) R.string.onb_mic_ok else R.string.onb_mic_test),
                    color = if (problem != null) c.orange else if (heard) c.turquoise else c.text,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun TextStep(vm: AppViewModel, settings: AppSettings) {
    val c = LocalMsColors.current
    Page(stringResource(R.string.style_setup_title), stringResource(R.string.style_setup_body)) {
        Card {
            CleanupLevels(settings.cleanupLevel) { vm.setCleanupLevel(it) }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(stringResource(R.string.onb_you_say), color = c.textDim, fontSize = 13.sp)
                Text(stringResource(R.string.onb_sample), color = c.textDim, fontSize = 15.sp, lineHeight = 21.sp)
                Text(stringResource(R.string.onb_you_get), color = c.turquoise, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                Text(
                    stringResource(
                        when (settings.cleanupLevel) {
                            "light" -> R.string.onb_sample_light
                            "high" -> R.string.onb_sample_high
                            else -> R.string.onb_sample_medium
                        },
                    ),
                    color = c.text,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Card {
            @Composable
            fun tone(group: StyleGroupId, tone: String, onPick: (String) -> Unit) = ChoiceRow(
                stringResource(group.title), stringResource(group.subtitle), StyleGroups.tones, tone,
                { stringResource(StyleGroups.labelForTone(it)) }, onPick,
            )
            tone(StyleGroupId.Messaging, settings.styleToneMessaging) {
                vm.saveStyleGroups(it, settings.styleToneEmail, settings.styleToneWork, settings.styleToneSocial)
            }
            tone(StyleGroupId.Email, settings.styleToneEmail) {
                vm.saveStyleGroups(settings.styleToneMessaging, it, settings.styleToneWork, settings.styleToneSocial)
            }
        }
    }
}

@Composable
private fun ButtonStep(
    vm: AppViewModel,
    settings: AppSettings,
    a11yOn: Boolean,
    overlayOn: Boolean,
    onOverlay: () -> Unit,
    onA11y: () -> Unit,
) {
    Page(stringResource(R.string.set_mic), stringResource(R.string.onb_button_body)) {
        Card {
            PickRow {
                PickCard(R.string.look_bubble, R.string.look_bubble_hint, settings.overlayStyle == OverlayStyle.Floating, Modifier.weight(1f)) {
                    vm.setOverlayStyle(OverlayStyle.Floating)
                }
                PickCard(R.string.look_bar, R.string.look_bar_hint, settings.overlayStyle == OverlayStyle.KeyboardBar, Modifier.weight(1f)) {
                    vm.setOverlayStyle(OverlayStyle.KeyboardBar)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Card { MicPermissionRows(a11yOn, overlayOn, onOverlay, onA11y) }
        if (!a11yOn) {
            Text(
                stringResource(R.string.perm_restricted), color = LocalMsColors.current.textDim, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun TryStep(vm: AppViewModel, dictation: DictationUi) {
    val c = LocalMsColors.current
    var result by rememberSaveable { mutableStateOf("") }
    var tried by rememberSaveable { mutableStateOf(false) }
    var mine by rememberOwnTake(dictation, { vm.cancelDictation() }) {
        result = it
        vm.confirmDictation()
    }
    val phase = if (mine) dictation.phase else DictationPhase.Idle
    Page(stringResource(R.string.onb_try_title), stringResource(R.string.onb_try_body)) {
        Text(stringResource(R.string.onb_sample), color = c.text, fontSize = 18.sp, lineHeight = 26.sp)
        Column(
            Modifier.fillMaxWidth().padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            WindowsWaveform(dictation.levels, maxBarHeight = 32.dp)
            DictateFab(phase, onToggle = {
                when {
                    phase == DictationPhase.Error -> vm.retryDictation()
                    mine -> vm.holdEnd()
                    else -> {
                        mine = true
                        tried = true
                        result = ""
                        vm.holdStart()
                    }
                }
            })
            Text(
                when {
                    phase == DictationPhase.Error -> dictation.error ?: stringResource(R.string.err_didnt_catch)
                    phase == DictationPhase.Processing -> stringResource(R.string.scratch_writing)
                    mine -> stringResource(R.string.scratch_listening)
                    result.isNotEmpty() -> stringResource(R.string.onb_try_good)
                    tried -> stringResource(R.string.err_didnt_catch)
                    else -> stringResource(R.string.mic_tap)
                },
                color = if (phase == DictationPhase.Error) c.orange else c.textDim,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val text = result.ifEmpty { if (mine) dictation.liveText else "" }
        if (text.isNotEmpty()) Card {
            Text(text, color = c.text, fontSize = 17.sp, lineHeight = 25.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        }
    }
}

@Composable
private fun DoneStep() {
    val c = LocalMsColors.current
    Page(stringResource(R.string.onb_done_title), stringResource(R.string.onb_done_body)) {
        Card {
            listOf(Ico.Mic to R.string.home_tip_1, Ico.Note to R.string.home_tip_2, Ico.Pencil to R.string.home_tip_3).forEachIndexed { i, (icon, tip) ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MsIcon(icon, c.turquoise, enterDelay = 300 + i * 80)
                    Text(stringResource(tip), color = c.text, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun AuthStep(
    mode: AuthMode,
    busy: Boolean,
    error: String?,
    info: String?,
    email: String,
    password: String,
    username: String,
    onEmail: (String) -> Unit,
    onPassword: (String) -> Unit,
    onUsername: (String) -> Unit,
    onSignIn: () -> Unit,
    onSignUp: () -> Unit,
    onForgot: () -> Unit,
    onMode: (AuthMode) -> Unit,
) {
    val c = LocalMsColors.current
    val title = when (mode) {
        AuthMode.SignIn -> stringResource(R.string.auth_sign_in)
        AuthMode.SignUp -> stringResource(R.string.auth_create)
        AuthMode.Forgot -> stringResource(R.string.auth_reset)
    }
    val subtitle = when (mode) {
        AuthMode.SignIn -> stringResource(R.string.auth_sign_in_body)
        AuthMode.SignUp -> stringResource(R.string.auth_create_body)
        AuthMode.Forgot -> stringResource(R.string.auth_reset_body)
    }
    Text(title, style = DisplayLarge, color = c.text)
    Text(
        subtitle,
        color = c.textDim,
        fontSize = 14.sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
    )
    if (mode == AuthMode.SignUp) {
        Field(
            label = stringResource(R.string.auth_username),
            value = username,
            autofillTypes = listOf(AutofillType.NewUsername, AutofillType.Username),
            imeAction = ImeAction.Next,
            onChange = onUsername,
        )
        Spacer(Modifier.height(8.dp))
    }
    Field(
        label = stringResource(R.string.auth_email),
        value = email,
        type = KeyboardType.Email,
        autofillTypes = listOf(AutofillType.EmailAddress, AutofillType.Username),
        imeAction = if (mode == AuthMode.Forgot) ImeAction.Done else ImeAction.Next,
        onChange = onEmail,
    )
    if (mode != AuthMode.Forgot) {
        Spacer(Modifier.height(8.dp))
        PasswordField(
            password = password,
            onPassword = onPassword,
            newPassword = mode == AuthMode.SignUp,
        )
    }
    AnimatedVisibility(error != null) {
        Text(error.orEmpty(), color = c.error, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    }
    AnimatedVisibility(info != null) {
        Text(info.orEmpty(), color = c.turquoise, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    }
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = {
            when (mode) {
                AuthMode.SignIn -> onSignIn()
                AuthMode.SignUp -> onSignUp()
                AuthMode.Forgot -> onForgot()
            }
        },
        enabled = !busy,
        colors = ButtonDefaults.buttonColors(containerColor = c.turquoise, contentColor = c.onAccent),
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(28.dp),
    ) {
        if (busy) MsSpinner(color = c.onAccent)
        else Text(
            when (mode) {
                AuthMode.SignIn -> stringResource(R.string.auth_sign_in)
                AuthMode.SignUp -> stringResource(R.string.auth_create)
                AuthMode.Forgot -> stringResource(R.string.auth_send_reset)
            },
        )
    }
    when (mode) {
        AuthMode.SignIn -> {
            TextButton(
                onClick = { onMode(AuthMode.Forgot) },
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Text(stringResource(R.string.auth_forgot), color = c.turquoise, fontSize = 15.sp)
            }
            OutlinedButton(
                onClick = { onMode(AuthMode.SignUp) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(28.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.turquoise),
                border = BorderStroke(1.dp, c.turquoise),
            ) {
                Text(stringResource(R.string.auth_sign_up))
            }
        }
        AuthMode.SignUp -> {
            TextButton(onClick = { onMode(AuthMode.SignIn) }) {
                Text(stringResource(R.string.auth_have_one), color = c.turquoise, fontSize = 15.sp)
            }
        }
        AuthMode.Forgot -> {
            TextButton(onClick = { onMode(AuthMode.SignIn) }) {
                Text(stringResource(R.string.auth_back), color = c.turquoise, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun PasswordField(
    password: String,
    onPassword: (String) -> Unit,
    newPassword: Boolean = false,
) {
    val c = LocalMsColors.current
    var visible by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableIntStateOf(0) }

    LaunchedEffect(visible) {
        if (!visible) {
            secondsLeft = 0
            return@LaunchedEffect
        }
        secondsLeft = PasswordRevealSeconds
        while (secondsLeft > 0) {
            delay(1_000)
            secondsLeft -= 1
        }
        visible = false
    }

    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = password,
            onValueChange = onPassword,
            label = { Text(stringResource(R.string.auth_password)) },
            singleLine = true,
            visualTransformation = if (visible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
            ),
            trailingIcon = {
                val press = remember { MutableInteractionSource() }
                IconButton(onClick = { visible = !visible }, interactionSource = press) {
                    AnimatedContent(
                        targetState = visible,
                        transitionSpec = {
                            (
                                fadeIn(tween(140)) +
                                    scaleIn(spring(dampingRatio = 0.65f), initialScale = 0.72f)
                                ) togetherWith (
                                fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.72f)
                                )
                        },
                        label = "passwordEye",
                    ) { show ->
                        MsIcon(
                            if (show) Ico.EyeOff else Ico.Eye,
                            c.text,
                            contentDescription = stringResource(if (show) R.string.auth_hide else R.string.auth_show),
                            press = press,
                            enterDelay = if (show) 60 else -1,
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .autofill(
                    autofillTypes = listOf(
                        if (newPassword) AutofillType.NewPassword else AutofillType.Password,
                    ),
                    onFill = onPassword,
                ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = c.turquoise,
                focusedLabelColor = c.turquoise,
                unfocusedBorderColor = c.hairline,
                cursorColor = c.turquoise,
                focusedTextColor = c.text,
                unfocusedTextColor = c.text,
            ),
            shape = RoundedCornerShape(16.dp),
        )
        AnimatedVisibility(
            visible = visible && secondsLeft > 0,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(180)),
        ) {
            Text(
                text = stringResource(R.string.auth_hide_in, secondsLeft),
                color = c.textDim,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, start = 4.dp),
            )
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    type: KeyboardType = KeyboardType.Text,
    autofillTypes: List<AutofillType> = emptyList(),
    imeAction: ImeAction = ImeAction.Next,
    onChange: (String) -> Unit,
) {
    val c = LocalMsColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = type,
            imeAction = imeAction,
            autoCorrectEnabled = type != KeyboardType.Email && type != KeyboardType.Password,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (autofillTypes.isNotEmpty()) {
                    Modifier.autofill(autofillTypes = autofillTypes, onFill = onChange)
                } else {
                    Modifier
                },
            ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = c.turquoise,
            focusedLabelColor = c.turquoise,
            unfocusedBorderColor = c.hairline,
            cursorColor = c.turquoise,
            focusedTextColor = c.text,
            unfocusedTextColor = c.text,
        ),
        shape = RoundedCornerShape(16.dp),
    )
}

/** Marks a field for Samsung Pass / Google Autofill password managers. */
@Composable
private fun Modifier.autofill(
    autofillTypes: List<AutofillType>,
    onFill: (String) -> Unit,
): Modifier {
    val autofill = LocalAutofill.current
    val autofillTree = LocalAutofillTree.current
    val node = remember(autofillTypes) {
        AutofillNode(autofillTypes = autofillTypes, onFill = onFill)
    }
    DisposableEffect(node) {
        autofillTree += node
        onDispose { autofillTree.children.remove(node.id) }
    }
    return this
        .onGloballyPositioned { node.boundingBox = it.boundsInWindow() }
        .onFocusChanged { focusState ->
            autofill?.run {
                if (focusState.isFocused) {
                    requestAutofillForNode(node)
                } else {
                    cancelAutofillForNode(node)
                }
            }
        }
}
