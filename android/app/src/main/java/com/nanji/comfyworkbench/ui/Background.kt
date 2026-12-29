package com.nanji.comfyworkbench.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate

/**
 * 工作台页面的底：竖向三段渐变 + 几团径向光斑 + 一颗「底部极光」大光晕 + 几颗柔光点。
 *
 * 硬约束（这里被反复踩过，别再改回去）：
 *  1. 只允许两种绘制：**整屏铺满**的 `drawRect(brush)`，以及**边界完全透明**的 `drawCircle(brush)`。
 *  2. 绝不画「有边界的矩形」—— 旧实现底部那条极光带是
 *     `drawRect(Brush.horizontalGradient(...), topLeft = Offset(0f, h * 0.865f), size = Size(w, h * 0.11f))`，
 *     矩形的上沿 / 下沿就是一条整行亮度突变的硬边，落在玻璃底栏上方，
 *     就是用户截图里那条「横向分割线」。同理不要用 `drawLine`。
 *  3. 想要底部氛围色，用**圆心在屏幕下沿之外、半径远大于屏宽**的径向渐变（下面的 ③），
 *     它只有一段柔和过渡，在任何屏幕高度下都不可能长出边来。
 *  4. 不要 `saveLayer`，纯 drawRect / drawCircle，每帧代价可忽略。
 *
 * 颜色一律取自 [WbColors]，和 MaterialTheme 的 background 保持同一套，改色只改一处。
 */
fun DrawScope.drawPageBackdrop(scale: Float = 1f, alpha: Float = 1f) {
    // V3「暗房 DARKROOM」：近黑/浅灰画布，只在顶部保留克制的冷蓝环境光，
    // 让内容卡片、作品图和单一蓝色操作成为视觉焦点；所有光斑边界都必须透明。
    val dark = WbColors.isDark
    drawRect(
        brush = Brush.verticalGradient(
            0f to WbColors.PageTop,
            0.28f to WbColors.Bg,
            1f to WbColors.Bg,
        ),
        alpha = alpha,
    )
    val glowCenter = Offset(size.width * 0.86f, -size.height * 0.04f)
    val glowRadius = size.width * 0.86f
    drawCircle(
        brush = Brush.radialGradient(
            0f to WbColors.Blue.copy(alpha = if (dark) 0.075f else 0.055f),
            1f to Color.Transparent,
            center = glowCenter,
            radius = glowRadius,
        ),
        radius = glowRadius,
        center = glowCenter,
        alpha = alpha,
    )
    val coolCenter = Offset(size.width * 0.08f, size.height * 1.02f)
    val coolRadius = size.width * 0.82f
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0xFF3D6BFF).copy(alpha = if (dark) 0.040f else 0.035f),
            1f to Color.Transparent,
            center = coolCenter,
            radius = coolRadius,
        ),
        radius = coolRadius,
        center = coolCenter,
        alpha = alpha,
    )
    val warmCenter = Offset(size.width * 0.94f, size.height * 0.98f)
    val warmRadius = size.width * 0.66f
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0xFFFFB46B).copy(alpha = if (dark) 0.010f else 0.03f),
            1f to Color.Transparent,
            center = warmCenter,
            radius = warmRadius,
        ),
        radius = warmRadius,
        center = warmCenter,
        alpha = alpha,
    )
}
