package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.launch

/* ───────────────────────── 底栏 ───────────────────────── */

/** 底部页签：图标 + 文字（线框图标，全局统一，不再用 emoji）。 */
data class WbTab(val icon: WbIcon, val label: String, val badgeColor: Color? = null)

private val BarShape = ContinuousCapsule
private val BarInset = 7.dp
private val BarVerticalInset = 6.dp
private const val BarContainerAlpha = 0.18f

/**
 * iOS 27 悬浮液态玻璃底栏（Kyant Backdrop）。
 * 结构与交互对齐参考项目 LootArchive：
 *  - 底栏玻璃与选中块共用 18% 容器染色；选中块静止时不额外叠底色（透明度一致），
 *    只由图标/文字颜色区分，按下/拖动才出现 lens、高光、内阴影与投影；
 *  - 选中块浮在页签内容之上，采样 combinedBackdrop(页面, tabsBackdrop)：
 *    tabsBackdrop 里录着一份蓝染色的实心页签内容，因此长按拖动时选中块会像液态镜片
 *    一样折射、放大并带色散地扫过下方页签，而不是透出页面背景；
 *  - 按下整条底栏放大、页签内容放大，选中块从 56dp 膨胀到 78dp；
 *  - 拖动时选中块弹簧跟手、整条底栏跟手轻微横移，松手按甩动速度做横向拉伸/
 *    纵向挤压晃动，等吸附到最近页签后才收回按压态。
 */
@Composable
fun WbBottomBar(
    items: List<WbTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 68.dp,
) {
    if (items.isEmpty()) return
    val count = items.size
    val safeSelected = selectedIndex.coerceIn(0, count - 1)
    val latestSelectedIndex by rememberUpdatedState(safeSelected)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val dark = WbColors.isDark
    val backdrop = LocalWbBackdrop.current
    val animationScope = rememberCoroutineScope()
    val tabsBackdrop = rememberLayerBackdrop()
    val offsetAnimation = remember { Animatable(0f) }
    var currentIndex by remember { mutableIntStateOf(safeSelected) }
    var pendingCallback by remember { mutableStateOf<Int?>(null) }
    val selectionHeight = height - BarVerticalInset * 2
    val pressedScale = if (selectionHeight.value > 0f) {
        1f + 22f / selectionHeight.value
    } else {
        78f / 56f
    }
    val containerColor = if (dark) {
        Color(0xFF121212).copy(alpha = BarContainerAlpha)
    } else {
        Color(0xFFFBF9F6).copy(alpha = BarContainerAlpha)
    }
    val activeColor = if (dark) Color(0xFF9BD4FF) else WbColors.BlueDeep
    val inactiveColor = if (dark) Color.White.copy(alpha = 0.74f) else WbColors.Ink.copy(alpha = 0.62f)

    LaunchedEffect(pendingCallback) {
        val index = pendingCallback ?: return@LaunchedEffect
        withFrameNanos { }
        latestOnSelect(index)
        if (pendingCallback == index) pendingCallback = null
    }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.CenterStart,
    ) {
        val density = LocalDensity.current
        val maxWidthPx = constraints.maxWidth.toFloat()
        val insetPx = with(density) { BarInset.toPx() }
        val selectionHeightPx = with(density) { selectionHeight.toPx() }
        val tabWidthPx = ((maxWidthPx - insetPx * 2f) / count).coerceAtLeast(1f)
        val dampedDragAnimation = remember(animationScope, count, tabWidthPx) {
            WbDampedDragAnimation(
                animationScope = animationScope,
                initialValue = safeSelected.toFloat(),
                valueRange = 0f..(count - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = pressedScale,
                onDragStarted = {},
                onDragStopped = {
                    val targetIndex = targetValue.roundToInt().coerceIn(0, count - 1)
                    currentIndex = targetIndex
                    animateToValue(targetIndex.toFloat())
                    if (targetIndex != latestSelectedIndex) pendingCallback = targetIndex
                    animationScope.launch {
                        offsetAnimation.animateTo(
                            0f,
                            spring(dampingRatio = 0.8f, stiffness = 400f),
                        )
                    }
                },
                onDrag = { _, dragAmount ->
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx)
                            .coerceIn(0f, (count - 1).toFloat()),
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                },
            )
        }
        fun panelOffsetPx(): Float {
            val fraction = (offsetAnimation.value / maxWidthPx.coerceAtLeast(1f)).coerceIn(-1f, 1f)
            return insetPx * 2f * fraction.sign * EaseOut.transform(abs(fraction))
        }
        LaunchedEffect(safeSelected) {
            if (safeSelected != currentIndex) {
                currentIndex = safeSelected
                dampedDragAnimation.animateToValue(safeSelected.toFloat())
            }
        }
        val interactiveHighlight = remember(
            animationScope,
            selectionHeightPx,
            tabWidthPx,
            maxWidthPx,
            dampedDragAnimation,
        ) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, offset ->
                    val lensCenterX = (dampedDragAnimation.value + 0.5f) * tabWidthPx
                    Offset(
                        lensCenterX + (offset.x - tabWidthPx / 2f) + panelOffsetPx(),
                        size.height / 2f + (offset.y - selectionHeightPx / 2f),
                    )
                },
            )
        }
        val combinedBackdrop = if (backdrop != null) {
            rememberCombinedBackdrop(backdrop, tabsBackdrop)
        } else {
            null
        }
        fun selectTab(index: Int) {
            if (index != currentIndex) {
                currentIndex = index
                pendingCallback = index
                dampedDragAnimation.animateToValue(index.toFloat())
            }
        }

        // 底栏本体：与选中块共用同一套玻璃参数；按下由 pressProgress 驱动轻微放大。
        Row(
            Modifier
                .graphicsLayer { translationX = panelOffsetPx() }
                .then(
                    if (backdrop != null) {
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { ContinuousCapsule },
                            effects = {
                                vibrancy()
                                blur(8.dp.toPx())
                                lens(24.dp.toPx(), 24.dp.toPx())
                            },
                            layerBlock = {
                                val progress = dampedDragAnimation.pressProgress
                                val scale =
                                    1f + (16.dp.toPx() / size.width.coerceAtLeast(1f)) * progress
                                scaleX = scale
                                scaleY = scale
                            },
                            highlight = { Highlight.Default },
                            shadow = { Shadow.Default },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                    } else {
                        Modifier.wbLiquidGlass(BarShape, elevation = 18.dp)
                    },
                )
                .then(interactiveHighlight.modifier)
                .height(height)
                .fillMaxWidth()
                .padding(horizontal = BarInset, vertical = BarVerticalInset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, tab ->
                val selected = index == currentIndex
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            interactionSource = null,
                            indication = null,
                            role = Role.Tab,
                            onClick = { selectTab(index) },
                        )
                        .graphicsLayer {
                            val s = 1f + 0.2f * dampedDragAnimation.pressProgress
                            scaleX = s
                            scaleY = s
                        },
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        WbIconView(
                            tab.icon,
                            Modifier.size(22.dp),
                            tint = if (selected) activeColor else inactiveColor,
                            filled = selected,
                        )
                        if (tab.badgeColor != null) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 2.dp, y = (-1).dp)
                                    .size(7.dp)
                                    .background(tab.badgeColor, CircleShape),
                            )
                        }
                    }
                    Text(
                        tab.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            lineHeight = 12.sp,
                        ),
                        color = if (selected) activeColor else inactiveColor,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }

        // 采样层：隐藏但录制一份「底栏玻璃 + 蓝染色实心页签内容」到 tabsBackdrop，
        // 供选中块做液态镜片采样（未选中页签在被选中块扫过时也会呈现蓝染实心图标）。
        if (backdrop != null) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer { translationX = panelOffsetPx() }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { ContinuousCapsule },
                        effects = {
                            vibrancy()
                            blur(8.dp.toPx())
                            lens(24.dp.toPx(), 24.dp.toPx())
                        },
                        // 采样层只需要与底栏内部一致的玻璃底和染色页签内容；
                        // 不加高光/投影/内阴影，否则选中块静止时会透出二次边缘。
                        highlight = null,
                        shadow = null,
                        innerShadow = null,
                        onDrawSurface = { drawRect(containerColor) },
                    )
                    .then(interactiveHighlight.modifier)
                    .height(selectionHeight)
                    .fillMaxWidth()
                    .padding(horizontal = BarInset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { tab ->
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .graphicsLayer {
                                val s = 1f + 0.2f * dampedDragAnimation.pressProgress
                                scaleX = s
                                scaleY = s
                            },
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        WbIconView(tab.icon, Modifier.size(22.dp), tint = activeColor, filled = true)
                        Text(
                            tab.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 12.sp,
                            ),
                            color = activeColor,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // 选中块：浮在页签内容之上，负责镜片折射、按下膨胀、跟手拖动与松手晃动。
        if (currentIndex in items.indices) {
            Box(
                Modifier
                    .padding(horizontal = BarInset)
                    .graphicsLayer {
                        translationX = dampedDragAnimation.value * tabWidthPx + panelOffsetPx()
                    }
                    .then(interactiveHighlight.gestureModifier)
                    .then(dampedDragAnimation.modifier)
                    .then(
                        if (combinedBackdrop != null) {
                            Modifier.drawBackdrop(
                                backdrop = combinedBackdrop,
                                shape = { ContinuousCapsule },
                                effects = {
                                    val progress = dampedDragAnimation.pressProgress
                                    lens(
                                        10.dp.toPx() * progress,
                                        14.dp.toPx() * progress,
                                        chromaticAberration = true,
                                    )
                                },
                                highlight = {
                                    Highlight.Default.copy(alpha = dampedDragAnimation.pressProgress)
                                },
                                shadow = {
                                    Shadow(alpha = dampedDragAnimation.pressProgress)
                                },
                                innerShadow = {
                                    val progress = dampedDragAnimation.pressProgress
                                    InnerShadow(
                                        radius = 8.dp * progress,
                                        alpha = progress,
                                    )
                                },
                                layerBlock = {
                                    scaleX = dampedDragAnimation.scaleX
                                    scaleY = dampedDragAnimation.scaleY
                                    val velocity = dampedDragAnimation.velocity / 10f
                                    scaleX /= 1f - (velocity * 0.75f).coerceIn(-0.2f, 0.2f)
                                    scaleY *= 1f - (velocity * 0.25f).coerceIn(-0.2f, 0.2f)
                                },
                                onDrawSurface = {
                                    val progress = dampedDragAnimation.pressProgress
                                    // 静置不叠底色（与底栏同透明度），按下/拖动只加一点按压色。
                                    drawRect(Color.Black.copy(alpha = 0.03f * progress))
                                },
                            )
                        } else {
                            Modifier.wbLiquidGlass(ContinuousCapsule, elevation = 18.dp)
                        },
                    )
                    .height(selectionHeight)
                    .fillMaxWidth(1f / count),
            )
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
                0.55f to WbColors.PageBottom.copy(alpha = 0.55f),
                1f to WbColors.PageBottom,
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
