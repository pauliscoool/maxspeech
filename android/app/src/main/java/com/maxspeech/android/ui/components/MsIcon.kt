// Icon shapes adapted from Lucide (lucide.dev), ISC License, Copyright (c) Lucide Contributors.
package com.maxspeech.android.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

/** What a part of an icon does when the icon plays: once, then it rests exactly where it was. */
internal enum class Move { Still, Draw, Grow, Pop, Nudge, Swing, Spin, Slide }

/** One stroke of an icon on a 24x24 grid. [a]/[b]: distance for Nudge/Slide, degrees for Swing/Spin. */
internal class Part(
    d: String,
    val move: Move = Move.Still,
    val a: Float = 0f,
    val b: Float = 0f,
    val delay: Int = 0,
    val ms: Int = 420,
    val px: Float = Float.NaN,
    val py: Float = Float.NaN,
    val fill: Boolean = false,
) {
    val path = PathParser().parsePathString(d).toPath()
    val length = PathMeasure().run { setPath(path, false); length }
    private val box = path.getBounds()
    val pivot = Offset(
        if (px.isNaN()) box.center.x else px,
        if (py.isNaN()) (if (move == Move.Grow) box.bottom else box.center.y) else py,
    )
}

private const val RING = "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0"
private const val BOLT = "M15.914 4a1.5 1.5 0 00-2.474-1.561l-9 9A1.5 1.5 0 005.5 14h4.002a.5.5 0 01.471.666L8.086 20a1.5 1.5 0 002.475 1.56l9-9A1.5 1.5 0 0018.5 10h-3.997a.5.5 0 01-.472-.667z"
private const val SPEAKER = "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z"
private const val EYE = "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0"
private const val PUPIL = "M15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0"
private const val MIC_BODY = "M12 2a3 3 0 0 1 3 3v7a3 3 0 0 1-6 0V5a3 3 0 0 1 3-3z"
private const val MIC_ARM = "M19 10v2a7 7 0 0 1-14 0v-2"

/** The app's icons, each split into the parts that tell its story. [mirror]: flips in right-to-left languages. */
enum class Ico(private val build: () -> List<Part>, val mirror: Boolean = false) {
    Home({ listOf(
        Part("M3 10a2 2 0 0 1 .709-1.528l7-6a2 2 0 0 1 2.582 0l7 6A2 2 0 0 1 21 10", Move.Nudge, 0f, -1.5f),
        Part("M21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-9"),
        Part("M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8", Move.Grow, delay = 60),
    ) }),
    Sparkles({ listOf(
        Part("M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z", Move.Swing, 14f, ms = 520),
        Part("M20 2v4M22 4h-4", Move.Pop, delay = 90), Part("M6 20a2 2 0 1 1-4 0 2 2 0 1 1 4 0", Move.Pop, delay = 170),
    ) }),
    Crown({ listOf(
        Part("M11.562 3.266a.5.5 0 0 1 .876 0L15.39 8.87a1 1 0 0 0 1.516.294L21.183 5.5a.5.5 0 0 1 .798.519l-2.834 10.246a1 1 0 0 1-.956.734H5.81a1 1 0 0 1-.957-.734L2.02 6.02a.5.5 0 0 1 .798-.519l4.276 3.664a1 1 0 0 0 1.516-.294z", Move.Nudge, 0f, -1.5f),
        Part("M5 21h14", Move.Draw, delay = 80),
    ) }),
    Gear({ listOf(
        Part("M9.671 4.136a2.34 2.34 0 0 1 4.659 0 2.34 2.34 0 0 0 3.319 1.915 2.34 2.34 0 0 1 2.33 4.033 2.34 2.34 0 0 0 0 3.831 2.34 2.34 0 0 1-2.33 4.033 2.34 2.34 0 0 0-3.319 1.915 2.34 2.34 0 0 1-4.659 0 2.34 2.34 0 0 0-3.32-1.915 2.34 2.34 0 0 1-2.33-4.033 2.34 2.34 0 0 0 0-3.831A2.34 2.34 0 0 1 6.35 6.051a2.34 2.34 0 0 0 3.319-1.915", Move.Spin, 60f, ms = 600, px = 12f, py = 12f),
        Part(PUPIL),
    ) }),
    Info({ listOf(Part(RING), Part("M12 16v-4", Move.Grow, delay = 60), Part("M12 8h.01", Move.Nudge, 0f, -1.5f, delay = 60)) }),
    Chart({ listOf(Part("M5 21v-6", Move.Grow), Part("M12 21V9", Move.Grow, delay = 60), Part("M19 21V3", Move.Grow, delay = 120)) }),
    Mic({ listOf(Part("M12 19v3"), Part(MIC_ARM, Move.Draw, ms = 480), Part(MIC_BODY, Move.Nudge, 0f, -1.5f)) }),
    MicSolid({ listOf(Part("M12 19v3"), Part(MIC_ARM, Move.Draw, ms = 480), Part(MIC_BODY, Move.Nudge, 0f, -1.5f, fill = true)) }),
    Voice({ listOf(
        Part("M2 10v3", Move.Grow, py = 11.5f), Part("M6 6v11", Move.Grow, delay = 40, py = 11.5f), Part("M10 3v18", Move.Grow, delay = 80, py = 12f),
        Part("M14 8v7", Move.Grow, delay = 120, py = 11.5f), Part("M18 5v13", Move.Grow, delay = 160, py = 11.5f), Part("M22 10v3", Move.Grow, delay = 200, py = 11.5f),
    ) }),
    Note({ listOf(
        Part("M13.4 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-7.4"),
        Part("M2 6h4", Move.Slide, -1.5f), Part("M2 10h4", Move.Slide, -1.5f, delay = 40),
        Part("M2 14h4", Move.Slide, -1.5f, delay = 80), Part("M2 18h4", Move.Slide, -1.5f, delay = 120),
        Part("M21.378 5.626a1 1 0 1 0-3.004-3.004l-5.01 5.012a2 2 0 0 0-.506.854l-.837 2.87a.5.5 0 0 0 .62.62l2.87-.837a2 2 0 0 0 .854-.506z", Move.Swing, 14f, ms = 560, px = 12.5f, py = 11.5f),
    ) }),
    Back({ listOf(Part("m12 19-7-7 7-7", Move.Nudge, -1.5f), Part("M19 12H5", Move.Draw, ms = 360)) }, mirror = true),
    Search({ listOf(Part("m21 21-4.34-4.34", Move.Draw, ms = 320), Part("M19 11a8 8 0 1 1-16 0 8 8 0 1 1 16 0", Move.Nudge, -1f, -1f)) }),
    Close({ listOf(Part("M18 6 6 18", Move.Draw, ms = 300), Part("m6 6 12 12", Move.Draw, delay = 80, ms = 300)) }),
    Chevron({ listOf(Part("m9 18 6-6-6-6", Move.Nudge, 1.5f)) }, mirror = true),
    Down({ listOf(Part("m6 9 6 6 6-6", Move.Nudge, 0f, 1.5f)) }),
    Check({ listOf(Part("M4 12l5 5L20 6", Move.Draw, ms = 360)) }),
    Stop({ listOf(Part("M7 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z", Move.Pop, fill = true)) }),
    Pencil({ listOf(
        Part("M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z", Move.Swing, 10f, ms = 560, px = 2f, py = 22f),
        Part("m15 5 4 4", Move.Swing, 10f, ms = 560, px = 2f, py = 22f),
    ) }),
    Layers({ listOf(
        Part("M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z", Move.Nudge, 0f, -1.5f),
        Part("M2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12", Move.Slide, 0f, -2f, delay = 60),
        Part("M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17", Move.Slide, 0f, -2f, delay = 120),
    ) }),
    Access({ listOf(
        Part("M14 4a2 2 0 1 1-4 0 2 2 0 1 1 4 0", Move.Nudge, 0f, -1f), Part("M4 9h16", Move.Draw), Part("M12 9v6"),
        Part("m8 22 4-7 4 7", Move.Swing, 6f, px = 12f, py = 15f),
    ) }),
    Battery({ listOf(
        Part("M14.856 6H16a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-2.935M22 14v-4M5.14 18H4a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h2.936"),
        Part("m11 7-3 5h4l-3 5", Move.Draw),
    ) }),
    Palette({ listOf(
        Part("M12 22a1 1 0 0 1 0-20 10 9 0 0 1 10 9 5 5 0 0 1-5 5h-2.25a1.75 1.75 0 0 0-1.4 2.8l.3.4a1.75 1.75 0 0 1-1.4 2.8z"),
        Part("M6.5 12.5h.01", Move.Pop), Part("M8.5 7.5h.01", Move.Pop, delay = 60), Part("M13.5 6.5h.01", Move.Pop, delay = 120), Part("M17.5 10.5h.01", Move.Pop, delay = 180),
    ) }),
    Reset({ listOf(Part("M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8M3 3v5h5", Move.Spin, -180f, ms = 600, px = 12f, py = 12f)) }),
    Sync({ listOf(Part("M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8M21 3v5h-5M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16M8 16H3v5", Move.Spin, 180f, ms = 600, px = 12f, py = 12f)) }),
    User({ listOf(Part("M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2", Move.Slide, 0f, 1.5f), Part("M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0", Move.Nudge, 0f, 1.2f)) }),
    Languages({ listOf(
        Part("m5 8 6 6"), Part("m4 14 6-6 2-3"), Part("M2 5h12", Move.Draw), Part("M7 2h1"),
        Part("m22 22-5-10-5 10", Move.Slide, 0f, 1.5f, delay = 80), Part("M14 18h6", Move.Draw, delay = 160),
    ) }),
    Globe({ listOf(Part(RING), Part("M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20", Move.Draw, ms = 560), Part("M2 12h20", Move.Draw, delay = 80)) }),
    Sound({ listOf(Part(SPEAKER), Part("M16 9a5 5 0 0 1 0 6", Move.Slide, -1.5f, delay = 40), Part("M19.364 18.364a9 9 0 0 0 0-12.728", Move.Slide, -1.5f, delay = 120)) }, mirror = true),
    Shield({ listOf(
        Part("M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z"),
        Part("m9 12 2 2 4-4", Move.Draw, delay = 60),
    ) }),
    Trash({ listOf(
        Part("M10 11v6M14 11v6M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6"),
        Part("M3 6h18", Move.Swing, -8f, px = 21f, py = 6f), Part("M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2", Move.Swing, -8f, px = 21f, py = 6f),
    ) }),
    Bolt({ listOf(Part(BOLT, Move.Draw, ms = 560)) }),
    Clock({ listOf(Part(RING), Part("M12 6v6l4 2", Move.Spin, 60f, ms = 560, px = 12f, py = 12f)) }),
    Eye({ listOf(Part(EYE), Part(PUPIL, Move.Pop)) }),
    EyeOff({ listOf(Part(EYE), Part(PUPIL), Part("m2 2 20 20", Move.Draw, ms = 360)) }),
    Copy({ listOf(
        Part("M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z", Move.Nudge, 1.2f, 1.2f),
        Part("M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2", Move.Nudge, -1f, -1f),
    ) }),
    LogOut({ listOf(
        Part("m16 17 5-5-5-5", Move.Nudge, 1.5f), Part("M21 12H9", Move.Draw, ms = 360), Part("M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"),
    ) }, mirror = true),
    Link({ listOf(
        Part("M15 3h6v6", Move.Nudge, 1.2f, -1.2f), Part("M10 14 21 3", Move.Draw, ms = 360),
        Part("M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"),
    ) }, mirror = true),
    Share({ listOf(
        Part("M12 2v13", Move.Nudge, 0f, -1.5f), Part("m16 6-4-4-4 4", Move.Nudge, 0f, -1.5f), Part("M4 12v8a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8"),
    ) }),
    Phone({ listOf(
        Part("M7 2h10a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2z", Move.Swing, 8f), Part("M12 18h.01", Move.Pop, delay = 120),
    ) }),
    Monitor({ listOf(
        Part("M4 3h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z"), Part("M8 21h8", Move.Draw, delay = 100), Part("M12 17v4", Move.Draw, ms = 240),
    ) }),
    File({ listOf(
        Part("M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7z M14 2v4a2 2 0 0 0 2 2h4"),
        Part("M8 9h2", Move.Draw), Part("M8 13h8", Move.Draw, delay = 80), Part("M8 17h8", Move.Draw, delay = 160),
    ) }),
    Download({ listOf(
        Part("M12 15V3", Move.Nudge, 0f, 1.5f), Part("m7 10 5 5 5-5", Move.Nudge, 0f, 1.5f), Part("M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"),
    ) }),
    Sliders({ listOf(
        Part("M10 5H3M12 19H3M21 12h-9M21 19h-5M21 5h-7M8 12H3"),
        Part("M14 3v4", Move.Nudge, 1.5f), Part("M8 10v4", Move.Nudge, -1.5f, delay = 60), Part("M16 17v4", Move.Nudge, 1.5f, delay = 120),
    ) }),
    ;

    internal val parts: List<Part> by lazy(build)
}

/** Icon whose parts move once: on a press of its button ([press]), when it becomes [active], or [enterDelay] ms after it appears. */
@Composable
fun MsIcon(
    icon: Ico,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    press: InteractionSource? = null,
    active: Boolean = false,
    enterDelay: Int = -1,
) {
    val parts = icon.parts
    val total = remember(parts) { parts.maxOf { it.delay + it.ms }.toFloat() }
    val clock = remember(icon) { Animatable(total) }
    val allowed = LocalMotion.current.icons
    suspend fun play() {
        if (!allowed) return
        clock.snapTo(0f)
        clock.animateTo(total, tween(total.toInt(), easing = LinearEasing))
    }
    LaunchedEffect(press, icon, allowed) {
        press?.interactions?.filterIsInstance<PressInteraction.Press>()?.collectLatest { play() }
    }
    var wasActive by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (active && !wasActive) {
            wasActive = true
            play()
        }
        wasActive = active
    }
    if (enterDelay >= 0) LaunchedEffect(icon) {
        kotlinx.coroutines.delay(enterDelay.toLong())
        play()
    }
    Canvas(
        modifier.size(22.dp).then(
            if (contentDescription == null) Modifier else Modifier.semantics {
                this.contentDescription = contentDescription
                role = Role.Image
            },
        ),
    ) {
        val flip = icon.mirror && layoutDirection == LayoutDirection.Rtl
        withTransform({
            if (flip) scale(-1f, 1f)
            scale(size.minDimension / 24f, size.minDimension / 24f, Offset.Zero)
        }) { parts.forEach { drawPart(it, clock.value, tint) } }
    }
}

private fun DrawScope.drawPart(part: Part, now: Float, tint: Color) {
    val raw = ((now - part.delay) / part.ms).coerceIn(0f, 1f)
    val p = Settle.transform(raw)
    val away = sin(raw * PI).toFloat()
    val alpha = when (part.move) {
        Move.Pop, Move.Slide -> p
        else -> 1f
    }
    if (part.move == Move.Draw && p <= 0f) return
    withTransform({
        when (part.move) {
            Move.Grow -> scale(1f, lerp(0.25f, 1f, p), part.pivot)
            Move.Pop -> lerp(0.4f, 1f, p).let { scale(it, it, part.pivot) }
            Move.Nudge -> translate(part.a * away, part.b * away)
            Move.Swing -> rotate(part.a * sin(raw * 2 * PI).toFloat() * (1f - raw), part.pivot)
            Move.Spin -> rotate(part.a * (p - 1f), part.pivot)
            Move.Slide -> translate(part.a * (1f - p), part.b * (1f - p))
            else -> Unit
        }
    }) {
        val dash = if (part.move == Move.Draw && p < 1f) {
            PathEffect.dashPathEffect(floatArrayOf(part.length * p, part.length * 2f))
        } else {
            null
        }
        drawPath(part.path, tint, alpha, Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash))
        if (part.fill) drawPath(part.path, tint, alpha, Fill)
    }
}
