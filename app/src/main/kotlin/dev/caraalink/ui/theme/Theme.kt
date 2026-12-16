package dev.caraalink.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

/**
 * Light "clean" palette: near-white background, white cards with a hairline border, dark text,
 * teal when things are fine and amber when something needs you. Accents are the darker 600 shades
 * so they stay readable on white.
 */
object Dash {
    val Background = Color(0xFFF5F7F8)
    val Tile = Color(0xFFFFFFFF)
    val TileBorder = Color(0xFFE2E8EC)
    val Track = Color(0xFFEDF1F4)
    val Teal = Color(0xFF0D9488)
    val Cyan = Color(0xFF0891B2)
    val Amber = Color(0xFFD97706)
    val Orange = Color(0xFFEA580C)
    val Text = Color(0xFF0F172A)
    val Muted = Color(0xFF64748B)
    val Off = Color(0xFF94A3B8)
    /** Text and icons on a teal or amber fill. */
    val OnAccent = Color(0xFFFFFFFF)
    val GlowTeal = Color(0xFFE3F4F2)
    val GlowAmber = Color(0xFFFCF1DE)
    val GlowIdle = Color(0xFFEDF2F5)
}

private val Scheme = lightColorScheme(
    primary = Dash.Teal, onPrimary = Dash.OnAccent,
    primaryContainer = Dash.GlowTeal, onPrimaryContainer = Color(0xFF134E4A),
    secondary = Dash.Cyan, onSecondary = Dash.OnAccent,
    tertiary = Dash.Amber, onTertiary = Dash.OnAccent,
    tertiaryContainer = Dash.GlowAmber, onTertiaryContainer = Color(0xFF78350F),
    error = Color(0xFFDC2626), onError = Dash.OnAccent,
    background = Dash.Background, onBackground = Dash.Text,
    surface = Dash.Background, onSurface = Dash.Text,
    surfaceVariant = Dash.Track, onSurfaceVariant = Dash.Muted,
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFAFBFC),
    surfaceContainer = Dash.Tile, surfaceContainerHigh = Color(0xFFF1F5F7), surfaceContainerHighest = Color(0xFFE9EEF1),
    outline = Dash.TileBorder, outlineVariant = Dash.Track,
)

private val Base = Typography()
private val Type = Base.copy(
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.Bold),
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.Bold),
)

@Composable
fun AaBridgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type, content = content)
}
