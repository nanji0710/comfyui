package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/* 浅薄荷绿：参考 comfy-suishen 的浅色档，把蓝灰换成薄荷底 */
private val Mint = Color(0xFF3FA98A)
private val MintDeep = Color(0xFF2F8A70)
private val MintLight = Color(0xFF6FD0B0)
private val Bg = Color(0xFFF1F8F4)
private val SurfaceWhite = Color(0xFFFFFFFF)
private val SurfaceSoft = Color(0xFFE4F1EA)
private val TextPrimary = Color(0xFF23342C)
private val Muted = Color(0xFF5E7569)
private val Ok = Color(0xFF2F9E77)
private val Warn = Color(0xFFB07A2A)
private val Danger = Color(0xFFC0503E)

val AccentLight = MintDeep
val AccentSoft = Mint
val TextMuted = Muted
val StatusOk = Ok
val StatusWarn = Warn
val StatusDanger = Danger

private val Colors = lightColorScheme(
    primary = Mint,
    onPrimary = Color.White,
    primaryContainer = SurfaceSoft,
    onPrimaryContainer = MintDeep,
    secondary = MintLight,
    onSecondary = Color.White,
    background = Bg,
    onBackground = TextPrimary,
    surface = SurfaceWhite,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceSoft,
    onSurfaceVariant = Muted,
    outline = Color(0x33407A62),
    outlineVariant = Color(0x1F407A62),
    error = Danger,
    onError = Color.White,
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
        Surface(color = Color.Transparent, contentColor = TextPrimary) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFFF7FCF9), Bg)))
            ) {
                CompositionLocalProvider(LocalContentColor provides TextPrimary) {
                    content()
                }
            }
        }
    }
}
