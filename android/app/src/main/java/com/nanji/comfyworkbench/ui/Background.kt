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
 * 颜色一律取自 [GlassColors]，和 MaterialTheme 的 background 保持同一套，改色只改一处。
 */
fun DrawScope.drawPageBackdrop(scale: Float = 1f, alpha: Float = 1f) {
    val w = size.width
    val h = size.height
    val cx = w / 2f
    val cy = h / 2f

    // ① 整屏竖向渐变：铺满整个画布，四条边都在屏幕外，不构成任何线
    drawRect(
        brush = Brush.verticalGradient(
            0f to GlassColors.PageTop,
            0.55f to GlassColors.PageMid,
            1f to GlassColors.PageBottom,
        ),
        alpha = alpha,
    )

    translate(left = cx - cx * scale, top = cy - cy * scale) {
        val mint = Color(0xFF5ED6AE)
        val cyan = Color(0xFF46BEE4)
        val peach = Color(0xFFFFC9A0)

        // ② 氛围光斑：颜色在半径处衰减成透明，圆的边界永远不可见
        fun orb(center: Offset, radius: Float, core: Color, strength: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    0f to core,
                    0.5f to core.copy(alpha = 0.25f),
                    1f to Color.Transparent,
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
                alpha = strength * alpha,
            )
        }

        orb(Offset(w * 0.02f, h * 0.80f), w * 0.85f, mint, 0.30f)   // 左下薄荷
        orb(Offset(w * 1.02f, h * 0.58f), w * 0.72f, cyan, 0.22f)   // 右中青
        orb(Offset(w * 0.88f, h * 0.06f), w * 0.55f, peach, 0.26f)  // 右上桃
        orb(Offset(w * 0.40f, h * 0.33f), w * 0.40f, mint, 0.14f)   // 中间一层很淡的薄荷

        // ③ 底部极光：圆心在屏幕下沿之外（y = 1.02h），半径 1.1w。
        //    屏幕上只截到它最上面一段柔光，上下都没有边 —— 取代旧版那条矩形色带。
        val glowCenter = Offset(w * 0.5f, h * 1.02f)
        val glowRadius = w * 1.1f
        drawCircle(
            brush = Brush.radialGradient(
                0f to mint.copy(alpha = 0.40f),
                0.45f to cyan.copy(alpha = 0.16f),
                1f to Color.Transparent,
                center = glowCenter,
                radius = glowRadius,
            ),
            radius = glowRadius,
            center = glowCenter,
            alpha = alpha,
        )

        // ④ 三颗很小的柔光点（渐隐到透明，不是实心点，避免看起来像脏点）
        fun glowDot(center: Offset, radius: Float, core: Color) {
            drawCircle(
                brush = Brush.radialGradient(
                    0f to core.copy(alpha = 0.55f),
                    1f to Color.Transparent,
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
                alpha = alpha,
            )
        }

        glowDot(Offset(w * 0.18f, h * 0.70f), w * 0.055f, Color(0xFFB9F2DD))
        glowDot(Offset(w * 0.74f, h * 0.86f), w * 0.045f, Color(0xFFC5ECF8))
        glowDot(Offset(w * 0.90f, h * 0.40f), w * 0.035f, Color(0xFFFFE3CB))
    }
}
