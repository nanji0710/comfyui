package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Indigo = Color(0xFF87CBB4)
private val IndigoLight = Color(0xFFA3E5CE)
private val Violet = Color(0xFF77B8A3)
private val Bg = Color(0xFF1D232B)
private val Surface = Color(0xFF252D37)
private val Glass = Color(0xFF303A46)
private val TextPrimary = Color(0xFFE8EEF4)
private val Muted = Color(0xFFB8C4D1)
private val Ok = Color(0xFF87CBB4)
private val Warn = Color(0xFFDFC08A)
private val Danger = Color(0xFFF1AB9D)

val AccentLight = IndigoLight
val AccentSoft = Indigo
val TextMuted = Muted
val StatusOk = Ok
val StatusWarn = Warn
val StatusDanger = Danger

private val Colors = darkColorScheme(
    primary = Indigo,
    onPrimary = Color(0xFF152D26),
    primaryContainer = Color(0xFF29463F),
    onPrimaryContainer = IndigoLight,
    secondary = Violet,
    onSecondary = Color(0xFF152D26),
    background = Bg,
    onBackground = TextPrimary,
    surface = Surface,
    onSurface = TextPrimary,
    surfaceVariant = Glass,
    onSurfaceVariant = Muted,
    outline = Color(0x30BFCCD9),
    outlineVariant = Color(0x1CBFCCD9),
    error = Danger,
    onError = Color(0xFF2A1310),
)

private val Shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun WorkbenchTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, shapes = Shapes) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFF232B35), Bg)))
        ) {
            content()
        }
    }
}
