// Tab bar adapted from github.com/Kyant0/AndroidLiquidGlass 1.0.6 (LiquidBottomTabs), Apache License 2.0, Copyright Kyant.
package com.maxspeech.android.ui.components.liquid

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Blur needs Android 12; without it the glass must be nearly solid or text behind it shows through. */
private fun glassTint(light: Boolean, alpha: Float): Color =
    (if (light) Color(0xFFFAFAFA) else Color(0xFF18181B))
        .copy(alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) alpha else 0.94f)

/** Real glass for floating cards: blurs and bends whatever [backdrop] holds. Bending needs Android 13. */
fun Modifier.liquidGlass(backdrop: Backdrop, shape: Shape, light: Boolean): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        vibrancy()
        blur(10.dp.toPx())
        lens(16.dp.toPx(), 32.dp.toPx())
    },
    onDrawSurface = { drawRect(glassTint(light, 0.62f)) },
)

/** How much a tab grows while the glass pill is held over it. */
val LocalLiquidTabScale = staticCompositionLocalOf { { 1f } }

/** Glass tab bar: the pill is a lens that can be dragged across the tabs and magnifies what is under it. */
@Composable
fun LiquidTabBar(
    selected: Int,
    count: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop,
    accent: Color,
    light: Boolean,
    modifier: Modifier = Modifier,
    tabs: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(percent = 50)
    val tabsBackdrop = rememberLayerBackdrop()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    // Grows with the system font size so labels are never cut.
    val barHeight = with(density) { 51.dp + 13.sp.toDp() }

    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val barWidth = constraints.maxWidth.toFloat()
        val tabWidth by rememberUpdatedState(with(density) { (barWidth - 8.dp.toPx()) / count })
        val select by rememberUpdatedState(onSelect)
        val ltr by rememberUpdatedState(LocalLayoutDirection.current == LayoutDirection.Ltr)
        val scope = rememberCoroutineScope()
        val pull = remember { Animatable(0f) }
        fun panelOffset(): Float {
            val fraction = (pull.value / barWidth).coerceIn(-1f, 1f)
            return with(density) { 4.dp.toPx() } * fraction.sign * EaseOut.transform(abs(fraction))
        }

        val drag = remember(scope) {
            DampedDragAnimation(
                animationScope = scope,
                initialValue = selected.toFloat(),
                valueRange = 0f..(count - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 78f / 56f,
                onDragStarted = {},
                onDragStopped = {
                    val target = targetValue.roundToInt()
                    animateToValue(target.toFloat())
                    scope.launch { pull.animateTo(0f, spring(1f, 300f, 0.5f)) }
                    select(target)
                },
                onDrag = { _, amount ->
                    val before = targetValue.roundToInt()
                    val next = (targetValue + amount.x / tabWidth * if (ltr) 1f else -1f)
                        .coerceIn(0f, (count - 1).toFloat())
                    updateValue(next)
                    if (next.roundToInt() != before) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch { pull.snapTo(pull.value + amount.x) }
                },
            )
        }
        LaunchedEffect(selected) {
            if (drag.targetValue.roundToInt() != selected) drag.animateToValue(selected.toFloat())
        }
        val glow = remember(scope) {
            InteractiveHighlight(scope) { size, _ ->
                val x = (drag.value + 0.5f) * tabWidth
                Offset((if (ltr) x else size.width - x) + panelOffset(), size.height / 2f)
            }
        }

        Row(
            Modifier
                .graphicsLayer { translationX = panelOffset() }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(8.dp.toPx())
                        lens(24.dp.toPx(), 24.dp.toPx())
                    },
                    layerBlock = {
                        val scale = lerp(1f, 1f + 16.dp.toPx() / size.width, drag.pressProgress)
                        scaleX = scale
                        scaleY = scale
                    },
                    onDrawSurface = { drawRect(glassTint(light, 0.4f)) },
                )
                .then(glow.modifier)
                .height(barHeight)
                .fillMaxWidth()
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = tabs,
        )

        // Invisible accent-coloured copy of the tabs: what the pill shows through its lens.
        CompositionLocalProvider(LocalLiquidTabScale provides { lerp(1f, 1.2f, drag.pressProgress) }) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer { translationX = panelOffset() }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            vibrancy()
                            blur(8.dp.toPx())
                            lens(24.dp.toPx() * drag.pressProgress, 24.dp.toPx() * drag.pressProgress)
                        },
                        highlight = { Highlight.Default.copy(alpha = drag.pressProgress) },
                        onDrawSurface = { drawRect(glassTint(light, 0.4f)) },
                    )
                    .then(glow.modifier)
                    .height(barHeight - 8.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .graphicsLayer(colorFilter = ColorFilter.tint(accent)),
                verticalAlignment = Alignment.CenterVertically,
                content = tabs,
            )
        }

        Box(
            Modifier
                .padding(horizontal = 4.dp)
                .graphicsLayer {
                    translationX = panelOffset() +
                        if (ltr) drag.value * tabWidth else size.width - (drag.value + 1f) * tabWidth
                }
                .then(glow.gestureModifier)
                .then(drag.modifier)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop),
                    shape = { shape },
                    effects = {
                        lens(
                            10.dp.toPx() * drag.pressProgress,
                            14.dp.toPx() * drag.pressProgress,
                            chromaticAberration = true,
                        )
                    },
                    highlight = { Highlight.Default.copy(alpha = lerp(0.5f, 1f, drag.pressProgress)) },
                    shadow = { Shadow(alpha = drag.pressProgress) },
                    innerShadow = { InnerShadow(radius = 8.dp * drag.pressProgress, alpha = drag.pressProgress) },
                    layerBlock = {
                        val v = drag.velocity / 10f
                        scaleX = drag.scaleX / (1f - (v * 0.75f).coerceIn(-0.2f, 0.2f))
                        scaleY = drag.scaleY * (1f - (v * 0.25f).coerceIn(-0.2f, 0.2f))
                    },
                    onDrawSurface = {
                        drawRect(
                            if (light) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.1f),
                            alpha = 1f - drag.pressProgress,
                        )
                        drawRect(Color.Black.copy(alpha = 0.03f * drag.pressProgress))
                    },
                )
                .height(barHeight - 8.dp)
                .fillMaxWidth(1f / count),
        )
    }
}
