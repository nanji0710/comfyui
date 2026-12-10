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

private val Indigo = Color(0xFF7B8CFF)
private val IndigoLight = Color(0xFF93A0FF)
private val Violet = Color(0xFFB47CFF)
private val Bg = Color(0xFF0A0A0F)
private val Surface = Color(0xFF16161F)
private val Glass = Color(0xFF1A1A26)
private val TextPrimary = Color(0xFFEEF0F8)
private val Muted = Color(0xFFA0A3B8)
private val Ok = Color(0xFF34D399)
private val Warn = Color(0xFFFBBF24)
private val Danger = Color(0xFFF87171)

val AccentLight = IndigoLight
val AccentSoft = Indigo
val TextMuted = Muted
val StatusOk = Ok
val StatusWarn = Warn
val StatusDanger = Danger

private val Colors = darkColorScheme(
    primary = Indigo,
    onPrimary = Color(0xFF0B1020),
    primaryContainer = Color(0xFF2A2F52),
    onPrimaryContainer = IndigoLight,
    secondary = Violet,
    onSecondary = Color(0xFF0B1020),
    background = Bg,
    onBackground = TextPrimary,
    surface = Surface,
    onSurface = TextPrimary,
    surfaceVariant = Glass,
    onSurfaceVariant = Muted,
    outline = Color(0x22FFFFFF),
    outlineVariant = Color(0x14FFFFFF),
    error = Danger,
    onError = Color(0xFF2A0505),
)

private val Shapes = Shapes(
    extraSmall = RoundedCornerShape(9.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

@Composable
fun WorkbenchTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, shapes = Shapes) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFF10121F), Bg)))
        ) {
            content()
        }
    }
}
