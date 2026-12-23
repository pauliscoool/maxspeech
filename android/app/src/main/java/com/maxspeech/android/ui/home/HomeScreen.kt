package com.maxspeech.android.ui.home

import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.MsIconButton
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.text.format.DateFormat
import androidx.compose.ui.platform.LocalConfiguration
import com.maxspeech.android.data.Opt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import android.app.Activity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.HistoryEntity
import com.maxspeech.android.data.StyleGroupId
import com.maxspeech.android.ui.components.SurfaceCard
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.tools.Tool
import com.maxspeech.android.ui.tools.ToolRow
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop
import com.maxspeech.android.ui.theme.Orange
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    name: String,
    history: List<HistoryEntity>,
    totalWords: Int,
    activeDays: List<Long>,
    wordsUsed: Int,
    wordsLimit: Int,
    plan: com.maxspeech.android.data.PlanStatus,
    onOpenPlan: () -> Unit,
    onOpenTool: (Tool) -> Unit,
    appCount: Int,
    overlayReady: Boolean,
    a11yReady: Boolean,
    settings: AppSettings,
    onOpenSettings: () -> Unit,
    onOpenStyleEdit: () -> Unit,
    onSelectStyleGroup: (StyleGroupId) -> Unit,
    onCopy: (String) -> Unit,
    onDelete: (Long) -> Unit,
    onRetranscribe: (Long) -> Unit,
    showBack: Boolean = false,
) {
    val c = LocalMsColors.current
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var failedOnly by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    val filtered = remember(history, query, failedOnly) {
        history.filter { row ->
            (!failedOnly || row.failed) &&
                (
                    query.isBlank() ||
                        row.text.contains(query, true) ||
                        row.appName.contains(query, true) ||
                        row.errorMessage.contains(query, true)
                    )
        }
    }
    val locale = AppLocale.forNumbers(LocalConfiguration.current.locales[0])
    val today = stringResource(R.string.home_today)
    val yesterday = stringResource(R.string.home_yesterday)
    val grouped = remember(filtered, today) { groupByDay(filtered, locale, today, yesterday) }
    val time = rememberTimeFormat(settings)
    val failedCount = remember(history) { history.count { it.failed } }
    var pendingDelete by remember { mutableStateOf<HistoryEntity?>(null) }

    val scroll = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val searchBringer = remember { BringIntoViewRequester() }
    var searchRowHeight by remember { mutableStateOf(0) }
    val imeVisible = WindowInsets.isImeVisible
    val gapPx = with(LocalDensity.current) { 14.dp.toPx() }
    // Where the page sat before search opened, so closing slides it back.
    var scrollBeforeSearch by remember { mutableStateOf(0 to 0) }
    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            scrollBeforeSearch = scroll.firstVisibleItemIndex to scroll.firstVisibleItemScrollOffset
            runCatching { searchFocus.requestFocus() }
        } else {
            focusManager.clearFocus()
            scroll.animateScrollToItem(scrollBeforeSearch.first, scrollBeforeSearch.second)
        }
    }
    // Keyboard up: lift the search bar so it rests just above the keyboard with a small gap.
    LaunchedEffect(searchOpen, imeVisible) {
        if (searchOpen && imeVisible) {
            searchBringer.bringIntoView(Rect(0f, 0f, 1f, searchRowHeight + gapPx))
        }
    }

    Box(Modifier.fillMaxSize()) {
    // Lazy: a full history is 300 cards, and the glass tab bar redraws this page on every frame.
    LazyColumn(
        Modifier
            .fillMaxSize()
            .msBackdrop(c)
            .statusBarsPadding()
            .imePadding(),
        state = scroll,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 120.dp),
    ) {
        item(key = "top") {
        Column {
        if (showBack) {
            MsIconButton(Ico.Back, stringResource(R.string.back), { (ctx as? Activity)?.moveTaskToBack(true) })
        }
        Spacer(Modifier.height(8.dp))

        Text(if (name.isBlank()) stringResource(R.string.home_welcome_plain) else stringResource(R.string.home_welcome, name), style = DisplayLarge, color = c.text)

        Spacer(Modifier.height(16.dp))
        HomeSlides(
            plan = plan,
            history = history,
            totalWords = totalWords,
            activeDays = activeDays,
            settings = settings,
            onOpenPlan = onOpenPlan,
            onSelectStyleGroup = onSelectStyleGroup,
            onOpenStyleEdit = onOpenStyleEdit,
        )

        Spacer(Modifier.height(16.dp))
        ToolRow(onOpenTool)

        Spacer(Modifier.height(22.dp))
        // Compact toolbar: search expands on the left with a jump-slide; filter on the right.
        Row(
            Modifier
                .fillMaxWidth()
                .bringIntoViewRequester(searchBringer)
                .onSizeChanged { searchRowHeight = it.height }
                .animateContentSize(animationSpec = tween(260, easing = FastOutSlowInEasing)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurfaceCard(
                modifier = Modifier.then(if (searchOpen) Modifier.weight(1f) else Modifier),
                shape = RoundedCornerShape(percent = 50),
            ) {
                Row(
                    Modifier.padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val press = remember { MutableInteractionSource() }
                    IconButton(
                        onClick = {
                            searchOpen = !searchOpen
                            if (!searchOpen) query = ""
                        },
                        modifier = Modifier.size(44.dp),
                        interactionSource = press,
                    ) {
                        AnimatedContent(
                            targetState = searchOpen,
                            transitionSpec = {
                                (
                                    fadeIn(tween(160)) +
                                        expandHorizontally(
                                            animationSpec = tween(220, easing = FastOutSlowInEasing),
                                            expandFrom = Alignment.Start,
                                        )
                                    ) togetherWith (
                                    fadeOut(tween(120)) +
                                        shrinkHorizontally(
                                            animationSpec = tween(160, easing = FastOutSlowInEasing),
                                            shrinkTowards = Alignment.Start,
                                        )
                                    )
                            },
                            label = "searchIcon",
                        ) { open ->
                            MsIcon(
                                if (open) Ico.Close else Ico.Search,
                                c.text,
                                contentDescription = stringResource(if (open) R.string.home_search_close else R.string.search),
                                press = press,
                                enterDelay = if (open) 60 else -1,
                            )
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = searchOpen,
                        modifier = Modifier.weight(1f),
                        enter = expandHorizontally(
                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                            expandFrom = Alignment.Start,
                        ) + fadeIn(tween(180)),
                        exit = shrinkHorizontally(
                            animationSpec = tween(160, easing = FastOutSlowInEasing),
                            shrinkTowards = Alignment.Start,
                        ) + fadeOut(tween(120)),
                    ) {
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            cursorBrush = SolidColor(c.turquoise),
                            singleLine = true,
                            textStyle = TextStyle(color = c.text, fontSize = 15.sp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 12.dp)
                                .focusRequester(searchFocus),
                            decorationBox = { inner ->
                                Box {
                                    if (query.isEmpty()) {
                                        Text(stringResource(R.string.home_search_hint), color = c.textDim, fontSize = 15.sp)
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            val filterSlide by animateFloatAsState(
                targetValue = if (searchOpen) 6f else 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = 500f,
                ),
                label = "filterSlide",
            )
            SurfaceCard(
                modifier = Modifier.graphicsLayer { translationX = filterSlide },
                shape = RoundedCornerShape(percent = 50),
            ) {
                // Same 48dp height as the search circle; "All" stays a circle, "Failed" a pill.
                Box(
                    Modifier
                        .height(48.dp)
                        .widthIn(min = 48.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .clickable { failedOnly = !failedOnly }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(if (failedOnly) R.string.home_failed else R.string.home_all),
                        color = if (failedOnly) Orange else c.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        if (failedCount > 0 && !failedOnly) {
            Text(
                stringResource(R.string.home_failed_note, failedCount),
                color = c.textDim,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Spacer(Modifier.height(12.dp))
        if (filtered.isEmpty()) {
            SurfaceCard(Modifier.fillMaxWidth()) {
                Text(
                    when {
                        history.isEmpty() ->
                            stringResource(R.string.home_empty)
                        failedOnly -> stringResource(R.string.home_no_failed)
                        else -> stringResource(R.string.home_no_match)
                    },
                    color = c.textDim,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(18.dp),
                )
            }
        }
        }
        }
        grouped.forEach { (day, rows) ->
            item(key = day) {
                Text(
                    day,
                    color = c.textDim,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 14.dp, bottom = 8.dp),
                )
            }
            items(rows, key = { it.id }) { row ->
                HistoryRow(
                    row = row,
                    time = time,
                    onCopy = {
                        clip.setText(AnnotatedString(row.text))
                        onCopy(row.text)
                    },
                    onRequestDelete = { pendingDelete = row },
                    onRetranscribe = { onRetranscribe(row.id) },
                )
            }
        }
    }

        pendingDelete?.let { target ->
            DeleteTranscriptDialog(
                preview = target.text,
                onRetranscribe = {
                    pendingDelete = null
                    onRetranscribe(target.id)
                },
                onCancel = { pendingDelete = null },
                onDelete = {
                    pendingDelete = null
                    onDelete(target.id)
                },
            )
        }
    }
}

@Composable
private fun DeleteTranscriptDialog(
    preview: String,
    onRetranscribe: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalMsColors.current
    var ready by remember { mutableStateOf(false) }
    val noUndo = stringResource(R.string.home_no_undo)
    LaunchedEffect(Unit) { ready = true }
    val scale by animateFloatAsState(
        targetValue = if (ready) 1f else 0.72f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = 520f,
        ),
        label = "deleteJump",
    )
    val alpha by animateFloatAsState(
        targetValue = if (ready) 1f else 0f,
        animationSpec = tween(160),
        label = "deleteFade",
    )
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f * alpha))
                .clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .padding(horizontal = 28.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                    }
                    .clip(RoundedCornerShape(24.dp))
                    .background(c.surface)
                    .clickable(enabled = false) {}
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.home_delete_title),
                    color = c.text,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    preview.take(120).ifBlank { noUndo },
                    color = c.textDim,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    modifier = Modifier.padding(top = 10.dp, bottom = 22.dp),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DialogAction(
                        label = stringResource(R.string.home_retranscribe),
                        color = c.turquoise,
                        onClick = onRetranscribe,
                        modifier = Modifier.weight(1f),
                    )
                    DialogAction(
                        label = stringResource(R.string.cancel),
                        color = c.text,
                        fill = c.bgSoft,
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                    )
                    DialogAction(
                        label = stringResource(R.string.delete),
                        color = Color.White,
                        fill = c.error,
                        onClick = onDelete,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DialogAction(
    label: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Color = color.copy(alpha = 0.14f),
    enabled: Boolean = true,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(fill)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) color else color.copy(alpha = 0.4f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun HistoryRow(
    row: HistoryEntity,
    time: SimpleDateFormat,
    onCopy: () -> Unit,
    onRequestDelete: () -> Unit,
    onRetranscribe: () -> Unit,
) {
    val c = LocalMsColors.current
    var menuOpen by remember { mutableStateOf(false) }
    SurfaceCard(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            if (row.failed) {
                Text(
                    row.errorMessage.ifBlank { stringResource(R.string.home_dictation_failed) },
                    color = Orange,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Text(
                row.text,
                color = c.text,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                maxLines = 8,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                time.format(Date(row.createdAt)) + " · " + row.appName.ifBlank { "MaxSpeech" },
                color = c.textDim,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.copy),
                    color = c.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .border(1.dp, c.hairline, RoundedCornerShape(18.dp))
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                )
                Spacer(Modifier.weight(1f))
                if (row.failed) {
                    // Failed or cut-off dictation: re-send its saved recording, entry updates in place.
                    Text(
                        stringResource(R.string.home_retranscribe),
                        color = Orange,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .border(1.5.dp, Orange, RoundedCornerShape(18.dp))
                            .clickable(onClick = onRetranscribe)
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                    )
                }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        MoreToClose(open = menuOpen, color = c.text)
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.home_retranscribe)) },
                            onClick = {
                                menuOpen = false
                                onRetranscribe()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.copy)) },
                            onClick = {
                                menuOpen = false
                                onCopy()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete)) },
                            onClick = {
                                menuOpen = false
                                onRequestDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Three dots that morph into an X while the menu is open. */
@Composable
private fun MoreToClose(open: Boolean, color: Color) {
    val p by animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 600f),
        label = "moreToClose",
    )
    Canvas(Modifier.size(20.dp)) {
        val dot = 2.6.dp.toPx()
        val gap = 6.dp.toPx()
        val half = (7.dp.toPx() * p).coerceAtLeast(0.01f)
        val cx = size.width / 2
        val cy = size.height / 2
        drawCircle(color.copy(alpha = (1f - p * 1.6f).coerceIn(0f, 1f)), dot / 2, Offset(cx, cy))
        for ((dir, sign) in listOf(-1f to 1f, 1f to -1f)) {
            val y = cy + dir * gap * (1f - p)
            val a = 45f * sign * p * (Math.PI / 180f).toFloat()
            val dx = kotlin.math.cos(a) * half
            val dy = kotlin.math.sin(a) * half
            drawLine(color, Offset(cx - dx, y - dy), Offset(cx + dx, y + dy), dot, StrokeCap.Round)
        }
    }
}

/** Clock style from Settings → General; "auto" follows the phone. */
@Composable
private fun rememberTimeFormat(settings: AppSettings): SimpleDateFormat {
    val ctx = LocalContext.current
    val locale = AppLocale.forNumbers(LocalConfiguration.current.locales[0])
    val choice = settings[Opt.TimeFormat]
    return remember(locale, choice) {
        val full = if (choice == "auto") DateFormat.is24HourFormat(ctx) else choice == "24"
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, if (full) "Hm" else "hm"), locale)
    }
}

private fun groupByDay(items: List<HistoryEntity>, locale: Locale, today: String, yesterday: String): List<Pair<String, List<HistoryEntity>>> {
    val fmt = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEMMMd"), locale)
    val cal = Calendar.getInstance()
    val todayStart = cal.apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val yesterdayStart = todayStart - 24 * 60 * 60 * 1000L
    return items
        .groupBy { row ->
            when {
                row.createdAt >= todayStart -> today
                row.createdAt >= yesterdayStart -> yesterday
                else -> fmt.format(Date(row.createdAt))
            }
        }
        .entries
        .sortedByDescending { (_, rows) -> rows.maxOfOrNull { it.createdAt } ?: 0L }
        .map { it.key to it.value }
}
