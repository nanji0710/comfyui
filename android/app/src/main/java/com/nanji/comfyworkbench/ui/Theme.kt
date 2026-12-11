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
 * 浅薄荷色板。所有色值都来自 Design.kt 的 GlassColors，这里不再另造一套，
 * 免得「主题里的绿」和「玻璃里的绿」差一点点，看着像没对齐。
 */

/** 卡片 / 输入框这类浅底（GlassColors 里没有对应的语义名，单独留一个）。 */
private val SurfaceSoft = Color(0xFFE4F1EA)

private val Colors = lightColorScheme(
    primary = GlassColors.Mint,
    onPrimary = Color.White,
    primaryContainer = SurfaceSoft,
    onPrimaryContainer = GlassColors.MintDeep,
    secondary = GlassColors.MintLight,
    onSecondary = GlassColors.Ink,
    background = GlassColors.PageTop,
    onBackground = GlassColors.Ink,
    surface = Color.White,
    onSurface = GlassColors.Ink,
    surfaceVariant = SurfaceSoft,
    onSurfaceVariant = GlassColors.InkSoft,
    outline = Color(0x33407A62),
    outlineVariant = Color(0x1F407A62),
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
            color = GlassColors.PageTop,
            contentColor = GlassColors.Ink,
        ) {
            CompositionLocalProvider(LocalContentColor provides GlassColors.Ink) {
                content()
            }
        }
    }
}

/* ───────────────────────── 兼容旧名字 ─────────────────────────
 * AppRoot / Admin / Queue 里还在用这些顶层色常量，名字保留，色值统一指向 GlassColors。
 * 新代码请直接用 GlassColors.xxx。
 */
val AccentLight = GlassColors.MintDeep
val AccentSoft = GlassColors.Mint
val TextMuted = GlassColors.InkSoft
val StatusOk = GlassColors.Ok
val StatusWarn = GlassColors.Warn
val StatusDanger = GlassColors.Danger
