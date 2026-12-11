package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/* ───────────────────────── 底栏 ───────────────────────── */

/** 底部页签：图标 + 文字（线框图标，全局统一，不再用 emoji）。 */
data class GlassTab(val icon: GlassIcon, val label: String)

private val BarShape = RoundedCornerShape(50)

/**
 * 悬浮玻璃底栏。
 *
 * 说明：安卓这套 Compose（1.9.4 + 该 GPU）里，「截层 + RenderEffect 实时模糊」试过
 * 两种实现（三方库 drawBackdrop、手写 GraphicsLayer.record + drawLayer）——截层在
 * 底栏里根本画不出来（红块/位移实验均无变化），模糊没有可作用的内容。
 * 所以这里采用稳妥方案：
 *  1. 内容区不再滚到底栏下面（AppRoot 留了 92dp 底部空间），从根上杜绝“内容透传”；
 *  2. 底栏用三层渐变玻璃：磨砂白主体 + 横向极光 + 顶部镜面高光 + 1dp 内描边 + 内反光；
 *  3. 选中胶囊单独一层更亮的玻璃，弹簧滑动 + 按压缩放；
 *  4. 图标文字画在最上层，永远不被胶囊盖住。
 */
@Composable
fun GlassBottomBar(
    items: List<GlassTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 64.dp,
) {
    if (items.isEmpty()) return
    val highlight = rememberInteractiveHighlight(intensity = 0.55f)
    val count = items.size
    val safeIndex = selectedIndex.coerceIn(-1, count - 1)
    val pillIndex by animateFloatAsState(
        targetValue = safeIndex.coerceAtLeast(0).toFloat(),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
        label = "tab-pill",
    )

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .then(highlight.gestureModifier),
    ) {
        val inset = 5.dp
        val cell = ((maxWidth - inset * 2) / count).coerceAtLeast(1.dp)

        // ① 磨砂玻璃主体（外描边 + 内反光都在 liquidGlass 里）
        Box(
            Modifier
                .fillMaxSize()
                .liquidGlass(
                    shape = BarShape,
                    tone = GlassTone.Frost,
                    elevation = 14.dp,
                    bodyAlpha = 0.88f,
                    specularAlpha = 1.2f,
                    reflectionAlpha = 1f,
                ),
        )

        // ② 极光染色：横向 mint→cyan→peach（只在胶囊里，做“液体”的颜色流动感）
        Box(
            Modifier
                .fillMaxSize()
                .liquidGlassClip(BarShape)
                .drawBehind { drawBarAurora() },
        )

        // ③ 顶部镜面高光 + 斜向反光 + 1dp 内描边：玻璃的“边”和厚度
        Box(
            Modifier
                .fillMaxSize()
                .liquidGlassClip(BarShape)
                .drawBehind { drawBarSheen() },
        )

        // ④ 跟手高光：按在底栏上时一团柔光跟着手指（必须裁在胶囊里，否则会闪出一块白方块）
        Box(Modifier.fillMaxSize().clip(BarShape).then(highlight.modifier))

        // ⑤ 选中胶囊：单独一层更亮的玻璃
        if (safeIndex in items.indices) {
            Box(
                Modifier
                    .offset { IntOffset((inset + cell * pillIndex).roundToPx(), 0) }
                    .width(cell)
                    .fillMaxHeight()
                    .padding(horizontal = 4.dp, vertical = 5.dp)
                    .graphicsLayer {
                        val scale = 1f + 0.025f * highlight.pressProgress
                        scaleX = scale
                        scaleY = scale
                    }
                    .liquidGlass(
                        shape = BarShape,
                        tone = GlassTone.Frost,
                        elevation = 4.dp,
                        bodyAlpha = 0.94f,
                        specularAlpha = 1.25f,
                        reflectionAlpha = 1f,
                    ),
            )
        }

        // ⑥ 图标 + 文字
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = inset),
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
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    GlassIconView(
                        tab.icon,
                        Modifier.size(21.dp),
                        tint = if (selected) GlassColors.MintDeep else GlassColors.InkFaint,
                    )
                    Text(
                        tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) GlassColors.MintDeep else GlassColors.InkSoft,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/* ───────────────────────── 底栏绘制 ───────────────────────── */

/** 极光：横向 mint→cyan→peach，两端收透明；再叠两团很小的径向补光。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBarAurora() {
    drawRect(
        Brush.horizontalGradient(
            0f to Color(0x38FF6FE0BE),
            0.26f to Color(0x3855C2E8),
            0.55f to Color(0x2EFFC79F),
            0.82f to Color(0x386FE0BE),
            1f to Color(0x00FFFFFF),
        )
    )
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0x3DA8F0D6),
            1f to Color.Transparent,
            center = Offset(size.width * 0.30f, size.height * 0.18f),
            radius = size.width * 0.55f,
        ),
        radius = size.width * 0.55f,
        center = Offset(size.width * 0.30f, size.height * 0.18f),
    )
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0x2E7FD8F0),
            1f to Color.Transparent,
            center = Offset(size.width * 0.70f, size.height * 0.95f),
            radius = size.width * 0.42f,
        ),
        radius = size.width * 0.42f,
        center = Offset(size.width * 0.70f, size.height * 0.95f),
    )
}

/** 镜面高光 + 底内反光 + 1dp 内描边（用路径描边，只画在胶囊内部）。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBarSheen() {
    val h = size.height
    val w = size.width
    // 顶部高光（上 34% 渐隐）
    drawRect(
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.55f),
            0.16f to Color.White.copy(alpha = 0.26f),
            0.34f to Color.Transparent,
            startY = 0f,
            endY = h,
        )
    )
    // 左上斜向反光（一小片，模拟光源）
    val gloss = Path().apply {
        moveTo(0f, 0f)
        lineTo(w * 0.34f, 0f)
        lineTo(w * 0.10f, h)
        lineTo(0f, h)
        close()
    }
    drawPath(
        gloss,
        Brush.horizontalGradient(
            0f to Color.White.copy(alpha = 0.20f),
            1f to Color.Transparent,
        ),
        style = Fill,
    )
    // 底部内反光（下 26%）
    drawRect(
        Brush.verticalGradient(
            0f to Color.Transparent,
            1f to Color.White.copy(alpha = 0.20f),
            startY = h * 0.74f,
            endY = h,
        )
    )
    // 胶囊内描边（白色半透明，贴着圆角走）
    val inset = 1.dp.toPx()
    drawRoundRect(
        color = Color.White.copy(alpha = 0.55f),
        topLeft = Offset(inset, inset),
        size = androidx.compose.ui.geometry.Size(w - inset * 2, h - inset * 2),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2),
        style = Stroke(width = 1.dp.toPx()),
    )
}

/** 只保留圆角裁剪的工具（避免把 drawBehind 的顺序搞乱）。 */
private fun Modifier.liquidGlassClip(shape: androidx.compose.ui.graphics.Shape): Modifier =
    this.clip(shape)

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
 * 专治「列表在视口下沿被切一条直边」。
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
