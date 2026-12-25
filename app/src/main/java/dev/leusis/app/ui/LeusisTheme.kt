package dev.leusis.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object LeusisColors {
    val BgDeep = Color(0xFF090D16)
    val SurfaceCard = Color(0xFF111827)
    val SurfaceInner = Color(0xFF0B1220)
    val BorderSubtle = Color(0xFF1F2937)
    val BorderActive = Color(0xFF164E63)
    val AccentCyan = Color(0xFF22D3EE)
    val AccentSky = Color(0xFF38BDF8)
    val AccentEmerald = Color(0xFF10B981)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentRed = Color(0xFFEF4444)
    val LogError = Color(0xFFFCA5A5)
    val LogInfo = Color(0xFF67E8F9)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val LeusisDarkColorScheme = darkColorScheme(
    primary = LeusisColors.AccentCyan,
    onPrimary = Color(0xFF062029),
    primaryContainer = Color(0xFF0E3A4A),
    onPrimaryContainer = LeusisColors.TextPrimary,
    secondary = LeusisColors.AccentSky,
    onSecondary = Color(0xFF082436),
    secondaryContainer = Color(0xFF132F46),
    onSecondaryContainer = LeusisColors.TextPrimary,
    tertiary = LeusisColors.AccentEmerald,
    onTertiary = Color(0xFF05291E),
    background = LeusisColors.BgDeep,
    onBackground = LeusisColors.TextPrimary,
    surface = LeusisColors.SurfaceCard,
    onSurface = LeusisColors.TextPrimary,
    surfaceVariant = LeusisColors.SurfaceInner,
    onSurfaceVariant = LeusisColors.TextSecondary,
    outline = LeusisColors.BorderSubtle,
    outlineVariant = Color(0xFF182233),
    error = LeusisColors.AccentRed,
    onError = Color.White,
    errorContainer = Color(0xFF3B1219),
    onErrorContainer = LeusisColors.LogError
)

@Composable
fun LeusisTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LeusisDarkColorScheme,
        content = content
    )
}
