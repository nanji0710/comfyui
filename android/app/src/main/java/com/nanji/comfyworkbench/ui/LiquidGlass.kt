package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ───────────────────────── 底栏 ───────────────────────── */

/** 底部页签：图标 + 文字（线框图标，全局统一，不再用 emoji）。 */
data class GlassTab(val icon: GlassIcon, val label: String)

private val BarShape = RoundedCornerShape(25.dp)

/**
 * 方案 B 的 iOS 悬浮页签栏：
 * 白色半透明胶囊 + 细描边 + 轻投影，选中项是蓝色浅底圆角块（图标/文字变蓝）。
 * 四个一级入口始终固定为：创作 / 作品 / 任务 / 我的。
 */
@Composable
fun GlassBottomBar(
    items: List<GlassTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 68.dp,
) {
    if (items.isEmpty()) return
    val count = items.size
    val safeIndex = selectedIndex.coerceIn(-1, count - 1)
    val pillIndex by animateFloatAsState(
        targetValue = safeIndex.coerceAtLeast(0).toFloat(),
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 420f),
        label = "tab-pill",
    )

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .liquidGlass(
                shape = BarShape,
                tone = GlassTone.Frost,
                elevation = 18.dp,
                borderAlpha = 1f,
            ),
    ) {
        val inset = 7.dp
        val cell = ((maxWidth - inset * 2) / count).coerceAtLeast(1.dp)

        // 选中项：浅蓝圆角块，随选中页签滑动
        if (safeIndex in items.indices) {
            Box(
                Modifier
                    .offset { IntOffset((inset + cell * pillIndex).roundToPx(), 0) }
                    .width(cell)
                    .fillMaxHeight()
                    .padding(horizontal = 3.dp, vertical = 7.dp)
                    .background(GlassColors.BlueSoft, RoundedCornerShape(18.dp)),
            )
        }

        // 图标 + 文字
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = inset, vertical = 6.dp),
        ) {
            items.forEachIndexed { index, tab ->
                val selected = index == safeIndex
                Column(
                    Modifier
                        .width(cell)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            interactionSource = null,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        ),
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    GlassIconView(
                        tab.icon,
                        Modifier.size(22.dp),
                        tint = if (selected) GlassColors.Blue else GlassColors.InkFaint,
                    )
                    Text(
                        tab.label,
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.5.sp,
                            lineHeight = 12.sp,
                        ),
                        color = if (selected) GlassColors.Blue else GlassColors.InkFaint,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

/**
 * 底部渐隐：内容滚到视口下沿时淡成页面底色，避免出现一条硬切边。
 * 用在「列表被固定按钮/页脚截断」的地方（如模板表单页），不要用在整页内容上。
 */
fun Modifier.fadeIntoPageBottom(fade: Dp = 72.dp): Modifier = this
    .drawWithContent {
        val h = fade.toPx()
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                0.55f to GlassColors.PageBottom.copy(alpha = 0.55f),
                1f to GlassColors.PageBottom,
                startY = size.height - h,
                endY = size.height,
            )
        )
    }

/**
 * 底部“溶解”：用 DstIn 把内容本身的 alpha 渐隐到 0（不是盖颜色），
 * 所以无论页面背景是什么渐变，边缘都自然消失，不会出现色带或硬边。
 */
fun Modifier.fadeOutBottom(fade: Dp = 28.dp): Modifier = this
    .drawWithContent {
        val h = fade.toPx()
        val rect = androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height)
        drawContext.canvas.saveLayer(rect, androidx.compose.ui.graphics.Paint())
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Black,
                1f to Color.Transparent,
                startY = size.height - h,
                endY = size.height,
            ),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
        drawContext.canvas.restore()
    }
