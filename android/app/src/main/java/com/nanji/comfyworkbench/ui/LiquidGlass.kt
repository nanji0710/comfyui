package com.nanji.comfyworkbench.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 页面级捕获层：悬浮玻璃组件从它采样背后的内容。 */
val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun ProvidePageBackdrop(backdrop: Backdrop, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPageBackdrop provides backdrop, content = content)
}

/* ───────────────────── 跟手高光（移植自 参考项目 / AndroidLiquidGlass） ───────────────────── */

internal class InteractiveHighlight(
    private val animationScope: CoroutineScope,
    private val position: (size: Size, offset: Offset) -> Offset = { _, offset -> offset },
    private val intensity: Float = 1f,
    private val radiusMultiplier: Float = 1.5f,
) {
    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val positionAnimation =
        Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)
    private var startPosition = Offset.Zero

    val pressProgress: Float get() = pressProgressAnimation.value
    val offset: Offset get() = positionAnimation.value - startPosition

    private val shader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        RuntimeShader(
            """
            uniform float2 size;
            layout(color) uniform half4 color;
            uniform float radius;
            uniform float2 position;

            half4 main(float2 coord) {
                float dist = distance(coord, position);
                float intensity = smoothstep(radius, radius * 0.5, dist);
                return color * intensity;
            }
            """
        )
    } else {
        null
    }

    val modifier: Modifier = Modifier.drawWithContent {
        val progress = pressProgressAnimation.value
        if (progress > 0f) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                drawRect(
                    Color.White.copy(0.08f * progress * intensity),
                    blendMode = BlendMode.Plus,
                )
                shader.apply {
                    val highlightPosition = position(size, positionAnimation.value)
                    setFloatUniform("size", size.width, size.height)
                    setColorUniform("color", Color.White.copy(0.15f * progress * intensity).toArgb())
                    setFloatUniform("radius", size.minDimension * radiusMultiplier)
                    setFloatUniform(
                        "position",
                        highlightPosition.x.fastCoerceIn(0f, size.width),
                        highlightPosition.y.fastCoerceIn(0f, size.height),
                    )
                }
                drawRect(ShaderBrush(shader), blendMode = BlendMode.Plus)
            } else {
                drawRect(
                    Color.White.copy(0.20f * progress * intensity),
                    blendMode = BlendMode.Plus,
                )
            }
        }
        drawContent()
    }

    val gestureModifier: Modifier = Modifier.pointerInput(animationScope) {
        inspectDragGestures(
            onDragStart = { down ->
                startPosition = down.position
                animationScope.launch {
                    launch { pressProgressAnimation.animateTo(1f, spring(0.5f, 300f, 0.001f)) }
                    launch { positionAnimation.snapTo(startPosition) }
                }
            },
            onDragEnd = {
                animationScope.launch {
                    launch { pressProgressAnimation.animateTo(0f, spring(0.5f, 300f)) }
                    launch { positionAnimation.animateTo(startPosition, spring(0.5f, 300f)) }
                }
            },
            onDragCancel = {
                animationScope.launch {
                    pressProgressAnimation.animateTo(0f, spring(0.5f, 300f))
                }
            },
        ) { change, _ -> animationScope.launch { positionAnimation.snapTo(change.position) } }
    }
}

internal suspend fun PointerInputScope.inspectDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
) {
    awaitEachGesture {
        val initialDown = awaitFirstDown(false, PointerEventPass.Initial)
        val down = awaitFirstDown(false)
        val first = initialDown
        onDragStart(down)
        onDrag(first, Offset.Zero)
        val upEvent = awaitDragUntilUp(
            pointerId = first.id,
            onMove = { onDrag(it, it.positionChange()) },
        )
        if (upEvent == null) onDragCancel() else onDragEnd(upEvent)
    }
}

private suspend inline fun AwaitPointerEventScope.awaitDragUntilUp(
    pointerId: PointerId,
    onMove: (PointerInputChange) -> Unit,
): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val change = awaitDragOrUp(pointer) ?: return null
        if (change.isConsumed) return null
        if (change.changedToUpIgnoreConsumed()) return change
        onMove(change)
        pointer = change.id
    }
}

private suspend inline fun AwaitPointerEventScope.awaitDragOrUp(pointerId: PointerId): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val event = awaitPointerEvent()
        val dragEvent = event.changes.fastFirstOrNull { it.id == pointer } ?: return null
        if (dragEvent.changedToUpIgnoreConsumed()) {
            val otherDown = event.changes.fastFirstOrNull { it.pressed }
            if (otherDown == null) return dragEvent else pointer = otherDown.id
        } else {
            val hasDragged = dragEvent.previousPosition != dragEvent.position
            if (hasDragged) return dragEvent
        }
    }
}

/* ───────────────────────── 玻璃按钮 ───────────────────────── */

@Composable
fun LiquidGlassButton(
    onClick: () -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val highlight = remember(scope) { InteractiveHighlight(scope) }
    val shape = ContinuousCapsule
    val filledBrush = Brush.verticalGradient(listOf(Color(0xFF58C3A2), Color(0xFF3FA98A)))
    val plainBrush = Brush.verticalGradient(listOf(Color(0xF7FFFFFF), Color(0xE8F1FAF5)))
    Row(
        modifier = modifier
            .clip(shape)
            .then(
                if (backdrop != null) {
                    Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            vibrancy()
                            blur(6.dp.toPx())
                            lens(16.dp.toPx(), 28.dp.toPx())
                        },
                        highlight = { Highlight.Default.copy(alpha = 0.6f) },
                        shadow = { Shadow(alpha = 0.28f) },
                        innerShadow = { InnerShadow(radius = 6.dp, alpha = 0.25f) },
                        onDrawSurface = {
                            if (filled) drawRect(filledBrush) else drawRect(Color.White.copy(alpha = 0.34f))
                        },
                    )
                } else {
                    Modifier
                        .then(
                            Modifier.drawWithContent {
                                drawRect(if (filled) filledBrush else plainBrush)
                                drawRect(
                                    Brush.verticalGradient(
                                        listOf(Color(0x66FFFFFF), Color(0x00FFFFFF)),
                                        startY = 0f,
                                        endY = size.height * 0.55f,
                                    )
                                )
                                drawContent()
                            }
                        )
                        .border(1.dp, Color(0x4DFFFFFF), shape)
                }
            )
            .graphicsLayer {
                val scale = lerp(1f, 0.97f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content,
    )
}

/* ───────────────────────── 玻璃胶囊（筛选/标签） ───────────────────────── */

@Composable
fun LiquidGlassChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
) {
    val scope = rememberCoroutineScope()
    val highlight = remember(scope) { InteractiveHighlight(scope) }
    val shape = ContinuousCapsule
    Box(
        modifier
            .clip(shape)
            .then(
                if (backdrop != null) {
                    Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            vibrancy()
                            blur(3.dp.toPx())
                            lens(14.dp.toPx(), 24.dp.toPx())
                        },
                        highlight = { Highlight.Default.copy(alpha = 0.7f) },
                        shadow = { Shadow(alpha = 0.20f) },
                        onDrawSurface = {
                            drawRect(
                                if (selected) Color(0xCCD9F0E7) else Color.White.copy(alpha = 0.30f)
                            )
                        },
                    )
                } else {
                    Modifier.drawWithContent {
                        drawRect(if (selected) Color(0xFFD9F0E7) else Color(0xF2FFFFFF))
                        drawRect(
                            Brush.verticalGradient(
                                listOf(Color(0x55FFFFFF), Color(0x00FFFFFF)),
                                startY = 0f,
                                endY = size.height * 0.6f,
                            )
                        )
                        drawContent()
                    }
                }
            )
            .graphicsLayer {
                val scale = lerp(1f, 0.95f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) AccentLight else TextMuted,
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 玻璃分段（普通/专业） ───────────────────────── */

@Composable
fun LiquidGlassSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
) {
    if (options.isEmpty()) return
    val shape = ContinuousCapsule
    val pillX by animateFloatAsState(
        targetValue = selectedIndex.coerceIn(0, options.lastIndex).toFloat(),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "segment",
    )
    BoxWithConstraints(
        modifier
            .height(38.dp)
            .clip(shape)
            .then(
                if (backdrop != null) {
                    Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            vibrancy()
                            blur(4.dp.toPx())
                            lens(14.dp.toPx(), 20.dp.toPx())
                        },
                        highlight = { Highlight.Default.copy(alpha = 0.5f) },
                        innerShadow = { InnerShadow(radius = 5.dp, alpha = 0.22f) },
                        onDrawSurface = { drawRect(Color(0x8CF2F8F4)) },
                    )
                } else {
                    Modifier.drawWithContent {
                        drawRect(Color(0x8CF2F8F4))
                        drawContent()
                    }
                }
            ),
    ) {
        val padding = 3.dp
        val cell = (maxWidth - padding * 2) / options.size
        if (backdrop != null) {
            Box(
                Modifier
                    .offset { IntOffset((padding + cell * pillX).roundToPx(), 0) }
                    .width(cell)
                    .fillMaxHeight()
                    .padding(vertical = padding)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { ContinuousCapsule },
                        effects = { lens(10.dp.toPx(), 16.dp.toPx(), chromaticAberration = true) },
                        highlight = { Highlight.Default },
                        shadow = { Shadow(alpha = 0.22f) },
                        onDrawSurface = { drawRect(Color.White.copy(alpha = 0.42f)) },
                    ),
            )
        } else {
            Box(
                Modifier
                    .offset { IntOffset((padding + cell * pillX).roundToPx(), 0) }
                    .width(cell)
                    .fillMaxHeight()
                    .padding(vertical = padding)
                    .clip(ContinuousCapsule)
                    .background(Color.White.copy(alpha = 0.62f)),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Box(
                    Modifier
                        .width(cell)
                        .fillMaxHeight()
                        .clickable(interactionSource = null, indication = null) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) AccentLight else TextMuted,
                    )
                }
            }
        }
    }
}

/* ───────────────────────── 玻璃底栏 ───────────────────────── */

@Composable
fun GlassBottomBar(
    items: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backdrop = LocalPageBackdrop.current
    val scope = rememberCoroutineScope()
    val highlight = remember(scope) { InteractiveHighlight(scope) }
    val shape = ContinuousCapsule
    val container = Color(0x1AFFFFFF)

    if (backdrop == null) {
        // 没有捕获层时退化成实色，保证可用
        Row(
            modifier
                .fillMaxWidth()
                .height(66.dp)
                .drawWithContent {
                    drawRoundRect(container.copy(alpha = 0.95f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
                    drawContent()
                }
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items.forEachIndexed { index, (icon, label) ->
                BottomTab(icon, label, index == selectedIndex, Modifier.weight(1f)) { onSelect(index) }
            }
        }
        return
    }

    BoxWithConstraints(modifier.fillMaxWidth().height(66.dp)) {
        val count = items.size.coerceAtLeast(1)
        val contentPadding = 6.dp
        val cell = (maxWidth - contentPadding * 2) / count
        val pillX by animateFloatAsState(
            targetValue = selectedIndex.coerceIn(0, count - 1).toFloat(),
            animationSpec = spring(dampingRatio = 0.75f, stiffness = 380f),
            label = "tab-pill",
        )

        // 1) 容器玻璃：实时采样 + 镜面高光 + 内阴影 + 外阴影 + 一层极光色
        Box(
            Modifier
                .fillMaxWidth()
                .height(66.dp)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(10.dp.toPx())
                        lens(24.dp.toPx(), 30.dp.toPx())
                    },
                    highlight = { Highlight.Default.copy(alpha = 0.9f) },
                    shadow = { Shadow(alpha = 0.30f) },
                    innerShadow = { InnerShadow(radius = 8.dp, alpha = 0.30f) },
                    onDrawSurface = {
                        drawRect(
                            Brush.horizontalGradient(
                                0f to Color(0x00FFFFFF),
                                0.16f to Color(0x8C6FE0BE),
                                0.40f to Color(0x8C55C2E8),
                                0.66f to Color(0x8CFFC79F),
                                0.86f to Color(0x8C6FE0BE),
                                1f to Color(0x00FFFFFF),
                            )
                        )
                        drawRect(container)
                    },
                )
                .then(highlight.modifier),
        )

        // 2) 选中胶囊：单独一层玻璃，带色散；画在标签下面，不挡字
        if (selectedIndex in items.indices) {
            Box(
                Modifier
                    .offset { IntOffset((contentPadding + cell * pillX).roundToPx(), 0) }
                    .width(cell)
                    .height(66.dp)
                    .padding(vertical = contentPadding)
                    .then(highlight.gestureModifier)
                    .graphicsLayer {
                        val progress = highlight.pressProgress
                        val scale = lerp(1f, 1.03f, progress)
                        scaleX = scale
                        scaleY = scale
                    }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { ContinuousCapsule },
                        effects = {
                            val progress = highlight.pressProgress
                            lens(
                                10.dp.toPx() * progress,
                                14.dp.toPx() * progress,
                                chromaticAberration = true,
                            )
                        },
                        highlight = { Highlight.Default.copy(alpha = 0.55f) },
                        shadow = { Shadow(alpha = 0.25f) },
                        innerShadow = { InnerShadow(radius = 6.dp, alpha = 0.22f) },
                        onDrawSurface = { drawRect(Color.White.copy(alpha = 0.34f)) },
                    ),
            )
        }

        // 3) 标签层
        Row(
            Modifier
                .fillMaxWidth()
                .height(66.dp)
                .padding(contentPadding),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            items.forEachIndexed { index, (icon, label) ->
                BottomTab(icon, label, index == selectedIndex, Modifier.weight(1f)) { onSelect(index) }
            }
        }
    }
}

@Composable
private fun BottomTab(
    icon: String,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .height(54.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Tab, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(icon, style = MaterialTheme.typography.titleMedium)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) AccentLight else TextMuted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
