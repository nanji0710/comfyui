package com.nanji.comfyworkbench.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/*
 * 方案 B「秩序与轻盈」分组主题：浅色 / 深色由 WbColors 语义色板驱动。
 */

/** 全局主题模式（system / light / dark），由设置页写入，WorkbenchTheme 订阅。 */
object ThemeState {
    var mode by mutableStateOf("system")
}

private fun buildScheme(dark: Boolean) = if (dark) darkColorScheme(
    primary = WbColors.Blue,
    onPrimary = Color.White,
    primaryContainer = WbColors.BlueSoft,
    onPrimaryContainer = WbColors.BlueDeep,
    secondary = WbColors.Purple,
    onSecondary = Color.White,
    background = WbColors.Bg,
    onBackground = WbColors.Ink,
    surface = WbColors.Surface,
    onSurface = WbColors.Ink,
    surfaceVariant = WbColors.Surface2,
    onSurfaceVariant = WbColors.InkSoft,
    outline = WbColors.LineStrong,
    outlineVariant = WbColors.Line,
    error = WbColors.Danger,
    onError = Color.White,
) else lightColorScheme(
    primary = WbColors.Blue,
    onPrimary = Color.White,
    primaryContainer = WbColors.BlueSoft,
    onPrimaryContainer = WbColors.BlueDeep,
    secondary = WbColors.Purple,
    onSecondary = Color.White,
    background = WbColors.Bg,
    onBackground = WbColors.Ink,
    surface = WbColors.Surface,
    onSurface = WbColors.Ink,
    surfaceVariant = WbColors.Surface2,
    onSurfaceVariant = WbColors.InkSoft,
    outline = WbColors.LineStrong,
    outlineVariant = WbColors.Line,
    error = WbColors.Danger,
    onError = Color.White,
)

/* 圆角统一走 design/tokens.json 生成值；卡片、胶囊、面板都在这套里选。 */
private val Shapes = Shapes(
    extraSmall = RoundedCornerShape(WbRadius.Sm),
    small = RoundedCornerShape(WbRadius.Md),
    medium = RoundedCornerShape(WbRadius.Lg),
    large = RoundedCornerShape(WbRadius.Xl),
    extraLarge = RoundedCornerShape(WbRadius.Xl),
)

private fun wbStyle(size: androidx.compose.ui.unit.TextUnit, line: androidx.compose.ui.unit.TextUnit, weight: Int) =
    TextStyle(fontSize = size, lineHeight = line, fontWeight = FontWeight(weight))

/* 7 档 Typography：由 design/tokens.json 生成（display / title / headline / body / callout / caption）。 */
private val WbTypography = Typography(
    displayLarge = wbStyle(WbTypeTokens.DisplaySize, WbTypeTokens.DisplayLineHeight, WbTypeTokens.DisplayWeight),
    headlineSmall = wbStyle(WbTypeTokens.HeadlineSize, WbTypeTokens.HeadlineLineHeight, WbTypeTokens.HeadlineWeight),
    titleLarge = wbStyle(WbTypeTokens.TitleSize, WbTypeTokens.TitleLineHeight, WbTypeTokens.TitleWeight),
    titleMedium = wbStyle(WbTypeTokens.HeadlineSize, WbTypeTokens.HeadlineLineHeight, WbTypeTokens.HeadlineWeight),
    bodyLarge = wbStyle(WbTypeTokens.BodySize, WbTypeTokens.BodyLineHeight, WbTypeTokens.BodyWeight),
    bodyMedium = wbStyle(WbTypeTokens.BodySize, WbTypeTokens.BodyLineHeight, WbTypeTokens.BodyWeight),
    bodySmall = wbStyle(WbTypeTokens.CalloutSize, WbTypeTokens.CalloutLineHeight, WbTypeTokens.CalloutWeight),
    labelLarge = wbStyle(WbTypeTokens.CalloutSize, WbTypeTokens.CalloutLineHeight, WbTypeTokens.CalloutWeight),
    labelMedium = wbStyle(WbTypeTokens.CaptionSize, WbTypeTokens.CaptionLineHeight, WbTypeTokens.CaptionWeight),
    labelSmall = wbStyle(WbTypeTokens.CaptionSize, WbTypeTokens.CaptionLineHeight, WbTypeTokens.CaptionWeight),
)

@Composable
fun WorkbenchTheme(content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (ThemeState.mode) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }
    WbColors.setDark(dark)
    val colors = buildScheme(dark)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = colors, shapes = Shapes, typography = WbTypography) {
        // 只负责一层「纯色底」。
        // 页面渐变（三段竖渐变 + 光斑）统一由 Background.kt 的 drawPageBackdrop() 画；
        // 这里绝不能再叠一层 verticalGradient —— 两层渐变叠一起会互相压色，
        // 在两层覆盖范围的交界处出现一条横向色阶带。
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = WbColors.Bg,
            contentColor = WbColors.Ink,
        ) {
            CompositionLocalProvider(LocalContentColor provides WbColors.Ink) {
                content()
            }
        }
    }
}
