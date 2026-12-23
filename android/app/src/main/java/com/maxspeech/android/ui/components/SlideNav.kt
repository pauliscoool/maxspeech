package com.maxspeech.android.ui.components

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Settings → Appearance: whether pages and icons may move. */
data class MotionPrefs(val pages: Boolean = true, val icons: Boolean = true)

val LocalMotion = staticCompositionLocalOf { MotionPrefs() }

/** The one easing curve of the app. */
val Settle = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Pages that push in from the side, with the page below moving a quarter as far. Swiping back drags
 * the page along with the finger (Android 14+); older phones and the back button play the same slide.
 */
@Composable
fun <T> SlideNav(
    page: T,
    depthOf: (T) -> Int,
    parentOf: (T) -> T,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backEnabled: Boolean = true,
    content: @Composable (T) -> Unit,
) {
    val seek = remember { SeekableTransitionState(page) }
    val transition = rememberTransition(seek, label = "slideNav")
    val saved = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current.pages
    val width by rememberUpdatedState(LocalWindowInfo.current.containerSize.width.coerceAtLeast(1).toFloat())

    LaunchedEffect(page) {
        if (motion) seek.animateTo(page, tween(380, easing = Settle)) else seek.snapTo(page)
    }
    PredictiveBackHandler(backEnabled && depthOf(page) > 0) { events ->
        val target = parentOf(page)
        try {
            events.collect { if (motion) seek.seekTo(it.dragged(width), target) }
            onBack()
        } catch (e: CancellationException) {
            // The finger went back: let the page settle where it was.
            scope.launch {
                animate(seek.fraction, 0f, animationSpec = tween(220, easing = Settle)) { value, _ ->
                    scope.launch { if (seek.targetState == target) seek.seekTo(value, target) }
                }
                seek.snapTo(page)
            }
            throw e
        }
    }

    transition.AnimatedContent(
        modifier = modifier,
        // Linear: the easing comes from animateTo, and a drag must match the finger exactly.
        transitionSpec = {
            val spec = tween<IntOffset>(300, easing = LinearEasing)
            val deeper = depthOf(targetState) > depthOf(initialState)
            ContentTransform(
                targetContentEnter = if (deeper) {
                    slideIntoContainer(SlideDirection.Start, spec)
                } else {
                    slideIntoContainer(SlideDirection.End, spec) { it / 4 }
                },
                initialContentExit = if (deeper) {
                    slideOutOfContainer(SlideDirection.Start, spec) { it / 4 }
                } else {
                    slideOutOfContainer(SlideDirection.End, spec)
                },
                targetContentZIndex = depthOf(targetState).toFloat(),
            )
        },
    ) { shown -> saved.SaveableStateProvider(shown.toString()) { content(shown) } }
}

/** How far the finger has pulled the page, 0..1 of the screen. */
private fun BackEventCompat.dragged(width: Float): Float {
    val distance = if (swipeEdge == BackEventCompat.EDGE_RIGHT) width - touchX else touchX
    val pulled = if (progress == 0f || distance.isNaN()) progress else distance / width
    return pulled.coerceIn(0f, 0.98f)
}
