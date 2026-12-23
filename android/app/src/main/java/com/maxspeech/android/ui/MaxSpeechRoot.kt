package com.maxspeech.android.ui

import android.app.Activity
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.annotation.StringRes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.maxspeech.android.R
import com.maxspeech.android.data.UiTheme
import androidx.core.view.WindowCompat
import com.maxspeech.android.data.Opt
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.SlideNav
import com.maxspeech.android.ui.settings.SettingsPage
import com.maxspeech.android.ui.theme.shownTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.maxspeech.android.MaxSpeechApp
import com.maxspeech.android.a11y.TextInjector
import com.maxspeech.android.overlay.OverlayService
import com.maxspeech.android.pipeline.DictationPhase
import com.maxspeech.android.ui.about.AboutScreen
import com.maxspeech.android.ui.components.liquid.LiquidTabBar
import com.maxspeech.android.ui.components.liquid.LocalLiquidTabScale
import com.maxspeech.android.ui.components.liquid.liquidGlass
import com.maxspeech.android.ui.components.MsSpinner
import com.maxspeech.android.ui.components.PageSlide
import com.maxspeech.android.ui.components.SplashPane
import com.maxspeech.android.ui.components.ThemeWipe
import com.maxspeech.android.ui.home.HomeScreen
import com.maxspeech.android.ui.home.HomeStats
import com.maxspeech.android.ui.onboarding.OnboardingScreen
import com.maxspeech.android.ui.settings.SettingsScreen
import com.maxspeech.android.ui.style.StyleScreen
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.tools.CommandsScreen
import com.maxspeech.android.ui.tools.InsightsScreen
import com.maxspeech.android.ui.tools.ScratchpadScreen
import com.maxspeech.android.ui.tools.Tool
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop
import com.maxspeech.android.ui.theme.MaxSpeechTheme
import com.maxspeech.android.ui.theme.Orange
import android.provider.Settings as AndroidSettings
import kotlinx.coroutines.launch

enum class Tab(@StringRes val label: Int, val icon: Ico) {
    Home(R.string.tab_home, Ico.Home),
    Style(R.string.tab_style, Ico.Sparkles),
    Plan(R.string.tab_plan, Ico.Crown),
    Settings(R.string.tab_settings, Ico.Gear),
    About(R.string.tab_about, Ico.Info),
}

@Composable
fun MaxSpeechRoot(vm: AppViewModel, openedFromOtherApp: Boolean = false) {
    val state by vm.state.collectAsStateWithLifecycle()
    MaxSpeechTheme(state.settings) {
        val ctx = LocalContext.current
        // Saved, because a new app language restarts the screen. The start page applies once settings are loaded.
        val start = if (openedFromOtherApp || !state.ready) "home" else state.settings[Opt.StartPage]
        var tab by rememberSaveable(state.ready) { mutableStateOf(if (start == "style") Tab.Style else Tab.Home) }
        var tool by rememberSaveable(state.ready) {
            mutableStateOf(if (start == "scratchpad") Tool.Scratchpad else if (start == "insights") Tool.Insights else null)
        }
        var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.Main) }
        val page = rememberLayerBackdrop()
        BackHandler(tab != Tab.Home) { tab = Tab.Home }
        val blockShots = state.settings.isOn(Opt.BlockShots)
        LaunchedEffect(blockShots) {
            val window = (ctx as? Activity)?.window ?: return@LaunchedEffect
            if (blockShots) window.addFlags(FLAG_SECURE) else window.clearFlags(FLAG_SECURE)
        }
        val lightTheme = shownTheme(state.settings) == UiTheme.Light
        LaunchedEffect(lightTheme) {
            val window = (ctx as? Activity)?.window ?: return@LaunchedEffect
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = lightTheme
        }
        fun openOverlaySettings() = ctx.startActivity(
            Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        var micOk by remember { mutableStateOf(TextInjector.micGranted(ctx)) }
        var overlayOk by remember { mutableStateOf(TextInjector.overlayGranted(ctx)) }
        var a11yOk by remember { mutableStateOf(TextInjector.isAccessibilityOn(ctx)) }
        val snack = remember { SnackbarHostState() }
        val lifecycle = LocalLifecycleOwner.current.lifecycle

        val micLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            micOk = granted || TextInjector.micGranted(ctx)
        }
        fun refreshPerms() {
            micOk = TextInjector.micGranted(ctx)
            overlayOk = TextInjector.overlayGranted(ctx)
            a11yOk = TextInjector.isAccessibilityOn(ctx)
        }

        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                refreshPerms()
                vm.refreshUsage()
            }
        }

        LaunchedEffect(state.toast) {
            state.toast?.let { snack.showSnackbar(it) }
        }

        val signedIn = state.user != null && state.user?.local != true

        // Floating mic only after cloud sign-in + overlay permission.
        LaunchedEffect(overlayOk, signedIn, a11yOk) {
            if (!signedIn) {
                MaxSpeechApp.instance.dictation.cancel()
                MaxSpeechApp.instance.floatingMic.hide()
                OverlayService.stop(ctx)
                return@LaunchedEffect
            }
            if (!overlayOk) {
                snack.showSnackbar(ctx.getString(R.string.snack_overlay))
                openOverlaySettings()
                return@LaunchedEffect
            }
            MaxSpeechApp.instance.floatingMic.ensureShown(ctx)
            OverlayService.start(ctx)
            if (!a11yOk) {
                snack.showSnackbar(ctx.getString(R.string.snack_a11y))
            }
        }
        LaunchedEffect(a11yOk, signedIn) {
            if (signedIn && !a11yOk) {
                // Give the snack a beat, then open Accessibility so Paul can flip MaxSpeech ON.
                kotlinx.coroutines.delay(900)
                if (!TextInjector.isAccessibilityOn(ctx)) {
                    ctx.startActivity(
                        Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }

        Box(Modifier.fillMaxSize().msBackdrop(LocalMsColors.current)) {
            when {
                !state.ready -> {
                    SplashPane {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("MaxSpeech", style = DisplayLarge, color = LocalMsColors.current.text)
                            Spacer(Modifier.height(18.dp))
                            MsSpinner()
                            Spacer(Modifier.height(12.dp))
                            Text(stringResource(R.string.loading), color = LocalMsColors.current.textDim, fontSize = 14.sp)
                        }
                    }
                }
                !signedIn || !state.settings.onboarded -> {
                    OnboardingScreen(
                        busy = state.authBusy,
                        error = state.authError,
                        info = state.authInfo,
                        authed = signedIn,
                        onSignIn = { e, p -> vm.signIn(e, p) },
                        onSignUp = { e, p, u -> vm.signUp(e, p, u) },
                        onForgot = { e -> vm.resetPassword(e) },
                        onClearFlash = { vm.clearAuthFlash() },
                        onMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onOverlay = {
                            openOverlaySettings()
                        },
                        onAppInfo = {
                            ctx.startActivity(
                                Intent(
                                    AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${ctx.packageName}"),
                                ),
                            )
                        },
                        onA11y = {
                            ctx.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onStyleGroups = vm::saveStyleGroups,
                        onDone = { vm.finishOnboarding() },
                        micGranted = micOk,
                        overlayGranted = overlayOk,
                        a11yGranted = a11yOk,
                        styleMessaging = state.settings.styleToneMessaging,
                        styleEmail = state.settings.styleToneEmail,
                        styleWork = state.settings.styleToneWork,
                        styleSocial = state.settings.styleToneSocial,
                    )
                }
                else -> {
                    val dictation by MaxSpeechApp.instance.dictation.ui.collectAsStateWithLifecycle()
                    LaunchedEffect(dictation.error) {
                        dictation.error?.let { snack.showSnackbar(it) }
                    }
                    val totals by vm.totals.collectAsStateWithLifecycle()
                    val activeDays by vm.activeDays.collectAsStateWithLifecycle()
                    val clip = LocalClipboardManager.current
                    val showUpgrade = state.plan.tier == com.maxspeech.android.data.PlanTier.Free
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().layerBackdrop(page)) {
                            if (showUpgrade) {
                                UpgradeNowBanner(
                                    onUpgrade = {
                                        tab = Tab.Plan
                                    },
                                )
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                PageSlide(tab, Modifier.fillMaxSize()) { current ->
                                    when (current) {
                                        Tab.Home -> SlideNav(tool, { if (it == null) 0 else 1 }, { null }, { tool = null }) { shown -> when (shown) {
                                            null -> HomeScreen(
                                                showBack = openedFromOtherApp,
                                                name = state.user?.username.orEmpty(),
                                                history = state.history,
                                                totalWords = totals.words,
                                                activeDays = activeDays,
                                                wordsUsed = state.plan.wordsUsed,
                                                wordsLimit = state.plan.weeklyLimit,
                                                appCount = state.appCount,
                                                overlayReady = overlayOk,
                                                a11yReady = a11yOk,
                                                settings = state.settings,
                                                plan = state.plan,
                                                onOpenPlan = {
                                                    tab = Tab.Plan
                                                },
                                                onOpenTool = { tool = it },
                                                onOpenSettings = { settingsPage = SettingsPage.Permissions; tab = Tab.Settings },
                                                onOpenStyleEdit = { tab = Tab.Style },
                                                onSelectStyleGroup = vm::setHomeStyleGroup,
                                                onCopy = vm::copied,
                                                onDelete = vm::deleteHistory,
                                                onRetranscribe = vm::retranscribe,
                                            )
                                            Tool.Insights -> InsightsScreen(
                                                totals = totals,
                                                activeDays = activeDays.size,
                                                streak = remember(activeDays) { HomeStats.streak(activeDays) },
                                                plan = state.plan,
                                                onOpenPlan = { tab = Tab.Plan },
                                                onBack = { tool = null },
                                            )
                                            Tool.Commands -> CommandsScreen(onBack = { tool = null })
                                            Tool.Scratchpad -> ScratchpadScreen(
                                                dictation = dictation,
                                                onStart = vm::holdStart,
                                                onStop = vm::holdEnd,
                                                onTaken = vm::confirmDictation,
                                                onCancel = vm::cancelDictation,
                                                onCopy = { clip.setText(AnnotatedString(it)); vm.copied(it) },
                                                onBack = { tool = null },
                                            )
                                        } }
                                        Tab.Style -> StyleScreen(
                                            settings = state.settings,
                                            selected = state.settings.toneOverride,
                                            onSelect = vm::setChip,
                                            profiles = state.profiles,
                                            onToggle = vm::toggleProfile,
                                            onProfileTone = vm::setProfileTone,
                                            snippets = state.snippets,
                                            dictionary = state.dictionary,
                                            onAddSnippet = vm::addSnippet,
                                            onDeleteSnippet = vm::deleteSnippet,
                                            onAddWord = vm::addWord,
                                            onDeleteWord = vm::deleteWord,
                                            onStyleGroups = vm::saveStyleGroups,
                                            overlayReady = overlayOk,
                                            a11yReady = a11yOk,
                                            onOpenSettings = { settingsPage = SettingsPage.Permissions; tab = Tab.Settings },
                                        )
                                        Tab.Plan -> com.maxspeech.android.ui.plan.PlanScreen(
                                            plan = state.plan,
                                            onBack = { tab = Tab.Home },
                                            onUpgrade = { vm.openBilling(it) },
                                            onManage = { vm.openBilling(null) },
                                            onRefresh = vm::refreshPlan,
                                        )
                                        Tab.Settings -> SettingsScreen(
                                            vm = vm,
                                            state = state,
                                            page = settingsPage,
                                            onPage = { settingsPage = it },
                                            a11yOn = a11yOk,
                                            overlayOn = overlayOk,
                                            onOpenPlan = { tab = Tab.Plan },
                                            onOpenOverlaySettings = ::openOverlaySettings,
                                            onOpenA11ySettings = { ctx.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                        )
                                        Tab.About -> AboutScreen()
                                    }
                                }
                            }
                        }
                        Column(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (dictation.phase == DictationPhase.Error) {
                                DictationRetryPill(
                                    message = dictation.error ?: stringResource(R.string.something_wrong),
                                    transcript = dictation.finalText.ifBlank { dictation.liveText },
                                    onRetry = vm::retryDictation,
                                    onDismiss = vm::cancelDictation,
                                    backdrop = page,
                                    modifier = Modifier
                                        .padding(horizontal = 20.dp)
                                        .padding(bottom = 10.dp),
                                )
                            }
                            GlassTabBar(
                                current = tab,
                                backdrop = page,
                                onSelect = {
                                    // Tapping the open tab goes back to its first page.
                                    if (it == tab) {
                                        settingsPage = SettingsPage.Main
                                        tool = null
                                    }
                                    tab = it
                                },
                            )
                        }
                    }
                }
            }
            UpdateBar(page, state.ready && state.settings.isOn(Opt.AutoUpdate), Modifier.align(Alignment.TopCenter))
            ThemeWipe(shownTheme(state.settings))
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp))
        }
    }
}

@Composable
private fun UpgradeNowBanner(onUpgrade: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Orange)
            .statusBarsPadding()
            .clickable(onClick = onUpgrade)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.banner_title),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.banner_body),
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 11.sp,
            )
        }
        Text(
            stringResource(R.string.banner_cta),
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = 0.28f))
                .padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun DictationRetryPill(
    message: String,
    transcript: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
) {
    val c = LocalMsColors.current
    val shape = RoundedCornerShape(28.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(backdrop, shape, c.light)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = message,
                color = c.text,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (transcript.isNotBlank()) {
                Text(
                    text = transcript,
                    color = c.textDim,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = stringResource(R.string.dismiss),
            color = c.textDim,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
        Text(
            text = stringResource(R.string.retry),
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Orange)
                .clickable(onClick = onRetry)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun GlassTabBar(
    current: Tab,
    backdrop: Backdrop,
    onSelect: (Tab) -> Unit,
) {
    val c = LocalMsColors.current
    LiquidTabBar(
        selected = current.ordinal,
        count = Tab.entries.size,
        onSelect = { onSelect(Tab.entries[it]) },
        backdrop = backdrop,
        accent = c.turquoise,
        light = c.light,
        modifier = Modifier
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Tab.entries.forEach { tab -> TabBtn(tab, active = tab == current, onClick = { onSelect(tab) }) }
    }
}

@Composable
private fun RowScope.TabBtn(tab: Tab, active: Boolean, onClick: () -> Unit) {
    val c = LocalMsColors.current
    val scale = LocalLiquidTabScale.current
    val press = remember { MutableInteractionSource() }
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .selectable(active, interactionSource = press, indication = null, role = Role.Tab, onClick = onClick)
            .graphicsLayer {
                scaleX = scale()
                scaleY = scale()
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        MsIcon(tab.icon, c.text, press = press, active = active)
        Text(
            stringResource(tab.label),
            color = c.text,
            autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 11.sp, stepSize = 0.5.sp),
            lineHeight = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 5.dp),
            maxLines = 1,
            softWrap = false,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
