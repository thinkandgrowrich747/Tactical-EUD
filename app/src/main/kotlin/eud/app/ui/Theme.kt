package eud.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Field = darkColorScheme(
    primary = Color(0xFF9CCC65),
    onPrimary = Color(0xFF102010),
    secondary = Color(0xFFFFCA28),
    background = Color(0xFF101410),
    surface = Color(0xFF182018),
    surfaceVariant = Color(0xFF243024),
    onBackground = Color(0xFFE0E8DC),
    onSurface = Color(0xFFE0E8DC),
    error = Color(0xFFFF5252),
)

/** Night mode: everything in dim red so you keep your night vision. */
private val NightRed = darkColorScheme(
    primary = Color(0xFFB71C1C),
    onPrimary = Color.Black,
    secondary = Color(0xFF8E0000),
    background = Color.Black,
    surface = Color(0xFF0A0000),
    surfaceVariant = Color(0xFF1A0000),
    onBackground = Color(0xFFC62828),
    onSurface = Color(0xFFC62828),
    onSurfaceVariant = Color(0xFF9A1C1C),
    error = Color(0xFFFF1744),
)

val SosRed = Color(0xFFD50000)

@Composable
fun EudTheme(nightRed: Boolean, content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (nightRed) NightRed else Field, content = content)
