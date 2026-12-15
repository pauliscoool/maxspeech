package com.maxspeech.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.maxspeech.android.data.UiTheme

/** The single accent (cyan-400). Name kept so every screen picks it up. */
val Turquoise = Color(0xFF22D3EE)
val TurquoiseDim = Color(0xFF06B6D4)
val Orange = Color(0xFFF97316)
val Hairline = Color.White.copy(alpha = 0.05f)

data class MsColors(
    val bg: Color,
    val bgSoft: Color,
    val surface: Color,
    val surface2: Color,
    val text: Color,
    val textDim: Color,
    val glassFill: Color,
    val hairline: Color,
    val turquoise: Color,
    val orange: Color,
    val error: Color,
    val capsule: Brush,
) {
    val light: Boolean get() = bg.luminance() > 0.5f
}

val LocalMsColors = staticCompositionLocalOf { darkColors(0.50f) }
val LocalGlassAlpha = staticCompositionLocalOf { 0.50f }
val LocalBlurStrength = staticCompositionLocalOf { 0.70f }

fun darkColors(glass: Float) = MsColors(
    bg = Color(0xFF111113),
    bgSoft = Color(0xFF18181B),
    surface = Color(0xFF1C1C1F),
    surface2 = Color(0xFF27272A),
    text = Color(0xFFFAFAFA),
    textDim = Color(0xFFA1A1AA),
    glassFill = Color.White.copy(alpha = 0.10f * (glass / 0.5f).coerceIn(0.15f, 2.2f)),
    hairline = Color.White.copy(alpha = 0.07f),
    turquoise = Turquoise,
    orange = Orange,
    error = Color(0xFFEF4444),
    capsule = Brush.linearGradient(listOf(Turquoise, Turquoise)),
)

fun grayColors(glass: Float) = darkColors(glass).copy(
    bg = Color(0xFF1C1C1E),
    bgSoft = Color(0xFF232326),
    surface = Color(0xFF2C2C2E),
    surface2 = Color(0xFF3A3A3C),
)

fun lightColors(glass: Float) = MsColors(
    bg = Color(0xFFEEF0F3),
    bgSoft = Color(0xFFE4E7EB),
    surface = Color(0xFFFAFBFC),
    surface2 = Color(0xFFF3F4F6),
    text = Color(0xFF141418),
    textDim = Color(0xFF5C5F6A),
    glassFill = Color.White.copy(alpha = 0.55f * (glass / 0.5f).coerceIn(0.2f, 1.6f)),
    hairline = Color(0x140F172A),
    turquoise = Color(0xFF0891B2),
    orange = Color(0xFFEA580C),
    error = Color(0xFFDC2626),
    capsule = Brush.linearGradient(listOf(Color(0xFF0891B2), Color(0xFF0891B2))),
)

/** Big serif number / headline, Wispr-style. */
val DisplayHero = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    fontSize = 44.sp,
    letterSpacing = (-0.8).sp,
    lineHeight = 50.sp,
)

val DisplayLarge = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 26.sp,
    letterSpacing = (-0.4).sp,
    lineHeight = 32.sp,
)

val TitleSmall = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Medium,
    fontSize = 13.sp,
    letterSpacing = 0.2.sp,
)

@Composable
fun MaxSpeechTheme(
    theme: UiTheme,
    glassAlpha: Float,
    blurStrength: Float = 0.70f,
    content: @Composable () -> Unit,
) {
    val colors = when (theme) {
        UiTheme.Dark -> darkColors(glassAlpha)
        UiTheme.Gray -> grayColors(glassAlpha)
        UiTheme.Light -> lightColors(glassAlpha)
    }
    val scheme = if (theme == UiTheme.Light) {
        lightColorScheme(
            background = colors.bg,
            surface = colors.surface,
            primary = colors.turquoise,
            onPrimary = Color.White,
            onBackground = colors.text,
            onSurface = colors.text,
        )
    } else {
        darkColorScheme(
            background = colors.bg,
            surface = colors.surface,
            primary = colors.turquoise,
            onPrimary = Color.Black,
            onBackground = colors.text,
            onSurface = colors.text,
        )
    }
    CompositionLocalProvider(
        LocalMsColors provides colors,
        LocalGlassAlpha provides glassAlpha,
        LocalBlurStrength provides blurStrength,
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** Page background: the flat colour plus a turquoise glow top-left and an orange glow bottom-right, like the website. */
fun Modifier.msBackdrop(c: MsColors): Modifier {
    val strength = if (c.bg.luminance() < 0.5f) 0.24f else 0.16f
    return background(c.bg).drawBehind {
        drawRect(
            Brush.radialGradient(
                listOf(c.turquoise.copy(alpha = strength), Color.Transparent),
                center = Offset(0f, size.height * 0.08f),
                radius = size.width * 1.15f,
            ),
        )
        drawRect(
            Brush.radialGradient(
                listOf(c.orange.copy(alpha = strength * 0.8f), Color.Transparent),
                center = Offset(size.width, size.height * 0.95f),
                radius = size.width * 1.05f,
            ),
        )
    }
}
