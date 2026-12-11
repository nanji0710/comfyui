package com.nanji.comfyworkbench.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate

/**
 * 工作台页面的底：薄荷渐变 + 三团彩色光斑 + 几颗光点 + 底部一条极光带。
 * 页面底色和玻璃底栏的「兜底玻璃底」共用同一份绘制，保证两边颜色一致 ——
 * 玻璃即使拿不到实时模糊（老 GPU / 新系统限制），也还是一块透色的玻璃，而不是白板。
 */
fun DrawScope.drawPageBackdrop(scale: Float = 1f, alpha: Float = 1f) {
    drawRect(
        Brush.verticalGradient(
            0f to Color(0xFFF8FDFB),
            0.55f to Color(0xFFE7F7F0),
            1f to Color(0xFFCDEDE1),
        )
    )

    val cx = size.width / 2f
    val cy = size.height / 2f
    translate(left = cx - cx * scale, top = cy - cy * scale) {
        fun orb(center: Offset, radius: Float, core: Color) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(core, core.copy(alpha = core.alpha * 0.35f), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
                alpha = alpha,
            )
        }
        val w = size.width
        val h = size.height
        orb(Offset(w * 0.05f, h * 0.86f), w * 0.82f, Color(0xB35ED6AE))
        orb(Offset(w * 0.98f, h * 0.60f), w * 0.72f, Color(0x9946BEE4))
        orb(Offset(w * 0.86f, h * 0.10f), w * 0.52f, Color(0x80FFC9A0))
        orb(Offset(w * 0.42f, h * 0.34f), w * 0.34f, Color(0x66A8EAD4))

        drawCircle(
            color = Color(0xCC6FE0BC).copy(alpha = 0.8f * alpha),
            radius = w * 0.06f,
            center = Offset(w * 0.18f, h * 0.72f),
        )
        drawCircle(
            color = Color(0xCC67C7EC).copy(alpha = 0.8f * alpha),
            radius = w * 0.05f,
            center = Offset(w * 0.72f, h * 0.88f),
        )
        drawCircle(
            color = Color(0x99FFD3B0).copy(alpha = 0.7f * alpha),
            radius = w * 0.04f,
            center = Offset(w * 0.90f, h * 0.42f),
        )

        // 底栏正后面的一条极光带
        drawRect(
            brush = Brush.horizontalGradient(
                0f to Color(0x00FFFFFF),
                0.18f to Color(0x8067E3C0),
                0.42f to Color(0x804CB6E8),
                0.68f to Color(0x80FFC59E),
                0.86f to Color(0x8067E3C0),
                1f to Color(0x00FFFFFF),
            ),
            topLeft = Offset(0f, h * 0.865f),
            size = androidx.compose.ui.geometry.Size(w, h * 0.11f),
            alpha = alpha,
        )
    }
}
