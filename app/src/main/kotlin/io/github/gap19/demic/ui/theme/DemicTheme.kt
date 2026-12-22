package io.github.gap19.demic.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.gap19.demic.data.PaperTheme

private val SystemDarkChromeColors = darkColorScheme(
    primary = Color(0xFFE6DFD3),
    onPrimary = Color(0xFF141312),
    secondary = Color(0xFFB8926A),
    onSecondary = Color(0xFF141312),
    background = Color(0xFF141312),
    onBackground = Color(0xFFE6DFD3),
    surface = Color(0xFF1B1917),
    onSurface = Color(0xFFE6DFD3),
    surfaceVariant = Color(0xFF25221F),
    onSurfaceVariant = Color(0xFF9E9487),
    outline = Color(0x2EE6DFD3),
    outlineVariant = Color(0x20E6DFD3)
)

private fun colorSchemeForPaper(paperTheme: PaperTheme): ColorScheme {
    val bg = Color(paperTheme.bgHex)
    val fg = Color(paperTheme.fgHex)
    val muted = Color(paperTheme.mutedHex)
    val accent = Color(paperTheme.accentHex)
    return if (paperTheme.isDark) {
        darkColorScheme(
            primary = fg,
            onPrimary = bg,
            secondary = accent,
            onSecondary = bg,
            background = bg,
            onBackground = fg,
            surface = Color(0xFF181614),
            onSurface = fg,
            surfaceVariant = Color(0xFF23201D),
            onSurfaceVariant = muted,
            outline = fg.copy(alpha = 0.18f),
            outlineVariant = fg.copy(alpha = 0.12f)
        )
    } else {
        val variant = when (paperTheme) {
            PaperTheme.CREAM -> Color(0xFFECE3D3)
            PaperTheme.SEPIA -> Color(0xFFE0CEB0)
            PaperTheme.EINK -> Color(0xFFDEDEDA)
            PaperTheme.WHITE -> Color(0xFFEFECE6)
            PaperTheme.NIGHT -> Color(0xFF23201D)
        }
        lightColorScheme(
            primary = fg,
            onPrimary = bg,
            secondary = accent,
            onSecondary = bg,
            background = bg,
            onBackground = fg,
            surface = bg,
            onSurface = fg,
            surfaceVariant = variant,
            onSurfaceVariant = muted,
            outline = fg.copy(alpha = 0.15f),
            outlineVariant = fg.copy(alpha = 0.12f)
        )
    }
}

/**
 * Exact ARGB color of the reading page after compositing the warm amber filter over the
 * active paper surface, used to synchronize the underlying Android window background.
 */
fun blendedPaperSurfaceArgb(paperTheme: PaperTheme, warmthLevel: Float): Int {
    val base = Color(paperTheme.bgHex)
    val clampedWarmth = warmthLevel.coerceIn(0f, 1f)
    if (clampedWarmth <= 0.01f) return base.toArgb()
    val amber = Color(0xFFFFA838).copy(alpha = clampedWarmth * 0.24f)
    return amber.compositeOver(base).toArgb()
}

private val EditorialTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp
    )
)

@Composable
fun DemicTheme(
    paperTheme: PaperTheme,
    dark: Boolean = paperTheme.isDark,
    content: @Composable () -> Unit
) {
    val colors = remember(paperTheme, dark) {
        if (dark && !paperTheme.isDark) SystemDarkChromeColors else colorSchemeForPaper(paperTheme)
    }
    MaterialTheme(
        colorScheme = colors,
        typography = EditorialTypography,
        content = content
    )
}
