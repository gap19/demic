package io.github.gap19.demic.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.gap19.demic.data.PaperTheme

private val EditorialLightColors = lightColorScheme(
    primary = Color(0xFF231F1C),
    onPrimary = Color(0xFFF6EFE2),
    secondary = Color(0xFF6E472B),
    onSecondary = Color(0xFFF6EFE2),
    background = Color(0xFFF6EFE2),
    onBackground = Color(0xFF231F1C),
    surface = Color(0xFFF6EFE2),
    onSurface = Color(0xFF231F1C),
    surfaceVariant = Color(0xFFECE3D3),
    onSurfaceVariant = Color(0xFF625950),
    outline = Color(0x26231F1C),
    outlineVariant = Color(0x1E231F1C)
)

private val EditorialDarkColors = darkColorScheme(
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
    val colors = if (dark) EditorialDarkColors else EditorialLightColors
    MaterialTheme(
        colorScheme = colors,
        typography = EditorialTypography,
        content = content
    )
}
