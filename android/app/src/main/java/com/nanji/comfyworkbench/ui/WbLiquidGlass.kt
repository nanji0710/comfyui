package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 页面级捕获层（Kyant Backdrop），供底栏/表单底栏/作品操作条等悬浮玻璃采样。
 * 与参考项目 LootArchive 的接线方式一致：页面内容放在 layerBackdrop 节点里，
 * 捕获层先画页面底渐变再录内容；悬浮玻璃画在捕获节点之外，避免自采样。
 */
val LocalWbBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun rememberWbBackdrop(): LayerBackdrop = rememberLayerBackdrop {
    drawPageBackdrop()
    drawContent()
}

/**
 * iOS 27 / 液态玻璃悬浮材质（Kyant Backdrop：vibrancy → blur → lens + 高光/内阴影/投影，
 * 与 LootArchive 的 ui/liquidglass 使用同一效果链与浅/深色板）。
 *
 * 在 [LocalWbBackdrop] 作用域内时真实采样身后内容并做 AGSL 模糊/折射，浅色主题是
 * 暖白半透明玻璃（#FBF9F6 14%）、深色主题是深色玻璃（#121212 14%），文字颜色跟随主题。
 * 不在采样作用域内的小胶囊/图标钮退回令牌渐变材质，保证任何位置都有玻璃观感。
 */
@Composable
fun Modifier.wbLiquidGlass(
    shape: Shape,
    elevation: Dp = 10.dp,
    strong: Boolean = false,
    bodyAlpha: Float = 1f,
    borderAlpha: Float = 1f,
): Modifier {
    val backdrop = LocalWbBackdrop.current
    val dark = WbColors.isDark
    if (backdrop != null) {
        val containerAlpha = (if (strong) 0.22f else 0.18f) * bodyAlpha.coerceIn(0.6f, 1.6f)
        val containerColor = if (dark) {
            Color(0xFF121212).copy(alpha = containerAlpha)
        } else {
            Color(0xFFFBF9F6).copy(alpha = containerAlpha)
        }
        return this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(8.dp.toPx())
                lens(24.dp.toPx(), 24.dp.toPx())
            },
            highlight = { Highlight.Default },
            shadow = { Shadow.Default },
            innerShadow = { InnerShadow.Default },
            onDrawSurface = { drawRect(containerColor) },
        )
    }

    // 没有页面捕获层时（页面内小胶囊/图标钮）退回多层渐变材质，保持统一外观。
    // 深色主题必须用深色半透明玻璃底 + 很淡的白色高光边；沿用浅色的白/灰
    // Lg* 渐变会在深色页面上变成突兀的灰色块。
    val body: Brush
    val rim: Brush
    val specColor: Color
    val causticColor: Color
    if (dark) {
        val topBase = Color(0xFF26262C).copy(
            alpha = ((if (strong) 0.88f else 0.80f) * bodyAlpha).coerceIn(0f, 1f),
        )
        val midBase = Color(0xFF1E1E23).copy(alpha = (0.72f * bodyAlpha).coerceIn(0f, 1f))
        val bottomBase = Color(0xFF18181C).copy(alpha = (0.76f * bodyAlpha).coerceIn(0f, 1f))
        body = Brush.verticalGradient(
            0f to topBase,
            0.55f to midBase,
            1f to bottomBase,
        )
        rim = Brush.verticalGradient(
            0f to Color.White.copy(alpha = (0.24f * borderAlpha).coerceIn(0f, 1f)),
            0.5f to Color.White.copy(alpha = (0.11f * borderAlpha).coerceIn(0f, 1f)),
            1f to Color.White.copy(alpha = (0.07f * borderAlpha).coerceIn(0f, 1f)),
        )
        specColor = Color.White.copy(alpha = (0.10f * borderAlpha).coerceIn(0f, 1f))
        causticColor = Color.White.copy(alpha = (0.05f * borderAlpha).coerceIn(0f, 1f))
    } else {
        val topBase = WbColors.LgEdge.copy(
            alpha = (WbColors.LgEdge.alpha * (if (strong) 0.55f else 0.42f) * 1.45f).coerceAtMost(0.95f),
        )
        val midBase = WbColors.LgStrong.copy(
            alpha = (WbColors.LgStrong.alpha * 0.92f * 1.45f).coerceAtMost(0.95f),
        )
        val bottomBase = WbColors.LgTint.copy(
            alpha = (WbColors.LgTint.alpha * 1.45f).coerceAtMost(0.95f),
        )
        body = Brush.verticalGradient(
            0f to topBase.copy(alpha = (topBase.alpha * bodyAlpha).coerceIn(0f, 1f)),
            0.55f to midBase.copy(alpha = (midBase.alpha * bodyAlpha).coerceIn(0f, 1f)),
            1f to bottomBase.copy(alpha = (bottomBase.alpha * bodyAlpha).coerceIn(0f, 1f)),
        )
        rim = Brush.verticalGradient(
            0f to WbColors.LgEdge.copy(alpha = (WbColors.LgEdge.alpha * borderAlpha).coerceIn(0f, 1f)),
            0.5f to WbColors.LgStroke.copy(alpha = (WbColors.LgStroke.alpha * borderAlpha).coerceIn(0f, 1f)),
            1f to WbColors.LgStroke.copy(
                alpha = (WbColors.LgStroke.alpha * 0.55f * borderAlpha).coerceIn(0f, 1f),
            ),
        )
        specColor = WbColors.LgSpec
        causticColor = WbColors.LgCaustic
    }
    val shadowElevation = (elevation * 0.55f).coerceAtMost(18.dp)
    return this
        .shadow(
            elevation = shadowElevation,
            shape = shape,
            clip = false,
            ambientColor = if (dark) Color(0x66000000) else Color(0x24141C28),
            spotColor = if (dark) Color(0x99000000) else Color(0x33141C28),
        )
        .clip(shape)
        .drawBehind {
            drawRect(brush = body)
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val specCenter = Offset(w * 0.16f, -h * 0.08f)
            val specRadius = w * 0.78f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(specColor, Color.Transparent),
                    center = specCenter,
                    radius = specRadius,
                ),
                radius = specRadius,
                center = specCenter,
            )
            val causticCenter = Offset(w * 0.5f, h * 1.12f)
            val causticRadius = w * 0.72f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(causticColor, Color.Transparent),
                    center = causticCenter,
                    radius = causticRadius,
                ),
                radius = causticRadius,
                center = causticCenter,
            )
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to WbColors.LgChromaL.copy(alpha = WbColors.LgChromaL.alpha * 0.12f),
                    0.10f to Color.Transparent,
                    0.90f to Color.Transparent,
                    1f to WbColors.LgChromaR.copy(alpha = WbColors.LgChromaR.alpha * 0.12f),
                ),
            )
            drawRect(
                brush = Brush.verticalGradient(
                    0.86f to Color.Transparent,
                    1f to Color.Black.copy(alpha = if (dark) 0.22f else 0.05f),
                ),
            )
        }
        .border(width = 1.dp, brush = rim, shape = shape)
}

/**
 * 玻璃按压材质动效（参考 LootArchive LiquidGlassButton）：
 * 按下时轻微膨胀；按住拖动时玻璃跟着手指做 tanh 阻尼位移，并沿拖动方向轻微拉伸、
 * 垂直方向轻微收窄（长按晃动/果冻感）；抬起后随 [InteractiveHighlight] 的弹簧归位。
 * grow=false（实底按钮）保持轻缩，不做跟手位移。
 */
internal fun Modifier.wbPressScale(
    highlight: InteractiveHighlight,
    grow: Boolean = true,
    amount: Float = 0.045f,
): Modifier = graphicsLayer {
    val progress = highlight.pressProgress
    if (!grow) {
        val scale = 1f - amount * progress
        scaleX = scale
        scaleY = scale
        return@graphicsLayer
    }
    val baseScale = 1f + amount * progress
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val maxDim = maxOf(w, h)
    val minDim = minOf(w, h)
    val offset = highlight.offset
    // 跟手阻尼位移：拖得越远越接近饱和，但不会跑出原位太远。
    translationX = minDim * tanh(0.05f * offset.x / minDim)
    translationY = minDim * tanh(0.05f * offset.y / minDim)
    // 沿拖动方向拉伸、垂直方向收窄，形成液态晃动。
    val dragScale = amount * 1.5f
    val angle = atan2(offset.y, offset.x)
    scaleX = baseScale + dragScale * abs(cos(angle) * offset.x / maxDim) * (w / h).coerceAtMost(1f)
    scaleY = baseScale + dragScale * abs(sin(angle) * offset.y / maxDim) * (h / w).coerceAtMost(1f)
    alpha = 1f
}
