package com.nanji.comfyworkbench.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/*
 * 方案 B「秩序与轻盈」浅色分组主题。所有色值都来自 Design.kt 的 GlassColors。
 */

private val SurfaceSoft = GlassColors.Surface2

private val Colors = lightColorScheme(
    primary = GlassColors.Blue,
    onPrimary = Color.White,
    primaryContainer = GlassColors.BlueSoft,
    onPrimaryContainer = GlassColors.BlueDeep,
    secondary = GlassColors.Purple,
    onSecondary = Color.White,
    background = GlassColors.Bg,
    onBackground = GlassColors.Ink,
    surface = GlassColors.Surface,
    onSurface = GlassColors.Ink,
    surfaceVariant = SurfaceSoft,
    onSurfaceVariant = GlassColors.InkSoft,
    outline = GlassColors.LineStrong,
    outlineVariant = GlassColors.Line,
    error = GlassColors.Danger,
    onError = Color.White,
)

/* 连续圆角：12 / 14 / 16 / 22 / 24，卡片、胶囊、面板都在这套里选，别再各页 dp 乱写。 */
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
        // 只负责一层「纯色底」。
        // 页面渐变（三段竖渐变 + 光斑）统一由 Background.kt 的 drawPageBackdrop() 画；
        // 这里绝不能再叠一层 verticalGradient —— 两层渐变叠一起会互相压色，
        // 在两层覆盖范围的交界处出现一条横向色阶带。
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = GlassColors.Bg,
            contentColor = GlassColors.Ink,
        ) {
            CompositionLocalProvider(LocalContentColor provides GlassColors.Ink) {
                content()
            }
        }
    }
}
