package com.nanji.comfyworkbench.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/** 页面级捕获层：悬浮玻璃组件从它采样背后的内容（Kyant Backdrop，同 参考项目）。 */
val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun ProvidePageBackdrop(backdrop: Backdrop, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPageBackdrop provides backdrop, content = content)
}

/**
 * 液态玻璃：vibrancy + blur + lens，表面再叠一层很薄的白，做出「玻璃压住背景」的观感。
 * Android 12 及以下由库内部退化成实色，不会崩。
 *
 * 注意：调用方必须画在**被采样图层之外**（采样方不能同时是被采样方），
 * 否则会自己采自己 —— 底栏/悬浮按钮要作为 layerBackdrop 的兄弟节点。
 */
fun Modifier.liquidGlass(
    backdrop: Backdrop,
    shape: Shape = ContinuousCapsule,
    surface: Color = Color(0x14FFFFFF),
    blurRadius: Dp = 20.dp,
    lensRadius: Dp = 32.dp,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        colorControls(brightness = 0.02f, saturation = 1.45f)
        vibrancy()
        blur(blurRadius.toPx())
        lens(lensRadius.toPx(), lensRadius.toPx())
    },
    onDrawSurface = {
        // 一层很薄的奶白 + 顶部镜面高光 + 底部一点点内反光
        drawRect(surface)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0x3DFFFFFF), Color(0x0FFFFFFF), Color(0x00FFFFFF)),
                startY = 0f,
                endY = size.height * 0.62f,
            ),
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0x00FFFFFF), Color(0x14FFFFFF)),
                startY = size.height * 0.72f,
                endY = size.height,
            ),
        )
    },
)

/** 圆角矩形玻璃（卡片/面板用），半径默认 22dp。 */
fun Modifier.liquidGlassPanel(
    backdrop: Backdrop,
    corner: Dp = 22.dp,
    surface: Color = Color(0x1FFFFFFF),
    blurRadius: Dp = 14.dp,
    lensRadius: Dp = 22.dp,
): Modifier = liquidGlass(
    backdrop = backdrop,
    shape = ContinuousRoundedRectangle(corner),
    surface = surface,
    blurRadius = blurRadius,
    lensRadius = lensRadius,
)
