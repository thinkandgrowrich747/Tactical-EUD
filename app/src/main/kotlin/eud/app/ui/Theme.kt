package eud.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Tactical palette: near-black, green phosphor, amber caution, cyan for air, red for threats. */
object Hud {
    val Black = Color(0xFF070A07)
    val Panel = Color(0xFF0E140E)
    val PanelHi = Color(0xFF152015)
    val Green = Color(0xFF7CFC6B)
    val GreenDim = Color(0xFF3F7A36)
    val GreenFaint = Color(0xFF1C2E1A)
    val Amber = Color(0xFFFFB300)
    val Cyan = Color(0xFF00E5FF)
    val Text = Color(0xFFD6E8D0)
    val TextDim = Color(0xFF8DA58A)
    val Red = Color(0xFFFF1744)
}

private val Field = darkColorScheme(
    primary = Hud.Green,
    onPrimary = Hud.Black,
    primaryContainer = Hud.GreenFaint,
    onPrimaryContainer = Hud.Green,
    secondary = Hud.Amber,
    onSecondary = Hud.Black,
    secondaryContainer = Color(0xFF2A2000),
    onSecondaryContainer = Hud.Amber,
    tertiary = Hud.Cyan,
    background = Hud.Black,
    onBackground = Hud.Text,
    surface = Hud.Panel,
    onSurface = Hud.Text,
    surfaceVariant = Hud.PanelHi,
    onSurfaceVariant = Hud.TextDim,
    surfaceContainer = Hud.Panel,
    surfaceContainerHigh = Hud.PanelHi,
    surfaceContainerHighest = Hud.PanelHi,
    surfaceContainerLow = Hud.Panel,
    outline = Hud.GreenDim,
    outlineVariant = Hud.GreenFaint,
    error = Hud.Red,
)

/** Night mode: everything in dim red so you keep your night vision. */
private val NightRed = darkColorScheme(
    primary = Color(0xFFC62828),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF2A0000),
    onPrimaryContainer = Color(0xFFC62828),
    secondary = Color(0xFF9A1C1C),
    onSecondary = Color.Black,
    tertiary = Color(0xFFB71C1C),
    background = Color.Black,
    surface = Color(0xFF0A0000),
    surfaceVariant = Color(0xFF160000),
    surfaceContainer = Color(0xFF0A0000),
    surfaceContainerHigh = Color(0xFF160000),
    surfaceContainerHighest = Color(0xFF160000),
    onBackground = Color(0xFFC62828),
    onSurface = Color(0xFFC62828),
    onSurfaceVariant = Color(0xFF8E1A1A),
    outline = Color(0xFF5A0F0F),
    outlineVariant = Color(0xFF2A0000),
    error = Color(0xFFFF1744),
)

val SosRed = Color(0xFFD50000)

private val Mono = FontFamily.Monospace

private fun t(size: Int, weight: FontWeight = FontWeight.Normal, spacing: Double = 0.0) =
    TextStyle(fontFamily = Mono, fontSize = size.sp, fontWeight = weight, letterSpacing = spacing.sp)

/** Monospace HUD typography; small labels are spaced out like instrument markings. */
private val HudType = Typography(
    displaySmall = t(32, FontWeight.Bold),
    headlineLarge = t(28, FontWeight.Bold),
    headlineMedium = t(24, FontWeight.Bold),
    headlineSmall = t(20, FontWeight.Bold, 1.0),
    titleLarge = t(18, FontWeight.Bold, 1.0),
    titleMedium = t(16, FontWeight.Bold, 1.0),
    titleSmall = t(14, FontWeight.Bold, 1.5),
    bodyLarge = t(15),
    bodyMedium = t(14),
    bodySmall = t(12),
    labelLarge = t(14, FontWeight.Bold, 1.0),
    labelMedium = t(12, FontWeight.Bold, 1.5),
    labelSmall = t(11, FontWeight.Normal, 1.0),
)

private val HudShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(2.dp),
    medium = RoundedCornerShape(3.dp),
    large = RoundedCornerShape(4.dp),
    extraLarge = RoundedCornerShape(4.dp),
)

@Composable
fun EudTheme(nightRed: Boolean, content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (nightRed) NightRed else Field, typography = HudType, shapes = HudShapes, content = content)
