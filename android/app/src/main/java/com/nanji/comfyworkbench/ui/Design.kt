package com.nanji.comfyworkbench.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/* ───────────────────────── 颜色 ───────────────────────── */

/** 全局统一的玻璃色板：所有页面只从这里取色，避免各页面各调一套。 */
object GlassColors {
    val Ink = Color(0xFF1F3129)
    val InkSoft = Color(0xFF546B60)
    val InkFaint = Color(0xFF7D9188)

    val Mint = Color(0xFF3FA98A)
    val MintDeep = Color(0xFF2C8468)
    val MintLight = Color(0xFF8FE0C4)
    val Cyan = Color(0xFF55C3E6)
    val Peach = Color(0xFFFFC79F)

    val Danger = Color(0xFFC9564A)
    val Ok = Color(0xFF2F9E77)
    val Warn = Color(0xFFB07A2A)
    val Info = Color(0xFF3F8ED6)

    /** 页面底色（和 Background.kt 的渐变保持一致）。 */
    val PageTop = Color(0xFFF9FDFB)
    val PageMid = Color(0xFFECF8F2)
    val PageBottom = Color(0xFFD3EFE4)
}

/** 玻璃的“口味”：只影响表面染色，结构/高光/描边全部统一。 */
enum class GlassTone {
    /** 默认磨砂白（卡片、普通按钮） */
    Frost,

    /** 更淡的一层（底栏、大面板） */
    Clear,

    /** 薄荷实心（主按钮、强调块） */
    Mint,

    /** 危险动作 */
    Danger,
}

/* ───────────────────────── 玻璃材质（统一入口） ───────────────────────── */

/**
 * 全局唯一的液体玻璃材质。
 *
 * 组成（从下到上）：
 *  1. 投影（Modifier.shadow，真实阴影，不吃 GPU 特效）
 *  2. 主体：竖直白色渐变 + 极淡极光染色
 *  3. 左上角柔光（径向）
 *  4. 顶部镜面高光（竖直渐变）
 *  5. 底部内反光
 *  6. 一圈渐变描边（顶部亮、底部暗）+ 底部一条极细暗线（玻璃厚度感）
 *
 * 注意：这里刻意不依赖 RenderEffect（个别机型/模拟器上 drawBackdrop 的
 * 模糊会整个失效，表现成“一点玻璃都没有”），纯渐变在任何设备上都能出效果。
 */
fun Modifier.liquidGlass(
    shape: Shape,
    tone: GlassTone = GlassTone.Frost,
    elevation: Dp = 6.dp,
    borderAlpha: Float = 1f,
    // 主体（磨砂玻璃底）的不透明度系数。只在“需要把背后的实时模糊透出来”的
    // 悬浮玻璃上用（底栏 0.50~0.58）。只乘主体渐变，镜面高光/描边/投影不乘，
    // 保证玻璃的“边”永远是亮的。默认 1f = 原有外观。
    bodyAlpha: Float = 1f,
    // 顶部镜面高光的强度系数（默认 1f）。底栏自己画高光时传 0f，避免和高光层叠加过曝。
    specularAlpha: Float = 1f,
    // 底部内反光的强度系数（默认 1f）。底栏压到 0.72 左右 ≈ 白 0.11。
    reflectionAlpha: Float = 1f,
): Modifier = this
    .shadow(
        elevation = elevation,
        shape = shape,
        clip = false,
        ambientColor = Color(0x1F2E7A62),
        spotColor = Color(0x332E7A62),
    )
    .clip(shape)
    .drawWithContent {
        val outline = shape.createOutline(size, layoutDirection, this)
        val body = bodyBrush(tone, size, bodyAlpha.coerceIn(0f, 1f))
        drawOutline(outline, brush = body)

        // 左上柔光：让玻璃看起来是“凸”的
        drawRadialLight(size, tone)

        // 顶部镜面高光（只覆盖上半段，越往下越透明）
        val specTop = specularTop(tone) * specularAlpha
        drawOutline(
            outline,
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = specTop),
                0.42f to Color.White.copy(alpha = specTop * 0.18f),
                0.62f to Color.Transparent,
                startY = 0f,
                endY = size.height,
            ),
        )

        // 底部内反光
        drawOutline(
            outline,
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                1f to Color.White.copy(alpha = 0.16f * reflectionAlpha),
                startY = size.height * 0.70f,
                endY = size.height,
            ),
        )

        drawContent()

        // 描边（画在内容之上，像玻璃的边）
        drawOutline(
            outline,
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.92f * borderAlpha),
                0.55f to Color.White.copy(alpha = 0.45f * borderAlpha),
                1f to Color.White.copy(alpha = 0.22f * borderAlpha),
            ),
            style = Stroke(width = 1.1.dp.toPx()),
        )
        // 底部极细的暗线：厚度感
        drawOutline(
            outline,
            color = Color(0x14102C22),
            style = Stroke(width = 0.9.dp.toPx()),
            alpha = 0.35f,
        )
    }

private fun DrawScope.bodyBrush(tone: GlassTone, size: Size, bodyAlpha: Float = 1f): Brush {
    val a = bodyAlpha.coerceIn(0f, 1f)
    return when (tone) {
        GlassTone.Frost -> Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.92f * a),
            0.55f to Color.White.copy(alpha = 0.80f * a),
            1f to Color.White.copy(alpha = 0.68f * a),
        )

        GlassTone.Clear -> Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.80f * a),
            1f to Color.White.copy(alpha = 0.58f * a),
        )

        GlassTone.Mint -> Brush.verticalGradient(
            0f to Color(0xFF57C3A3).copy(alpha = a),
            0.5f to Color(0xFF3FA98A).copy(alpha = a),
            1f to Color(0xFF2E8E74).copy(alpha = a),
        )

        GlassTone.Danger -> Brush.verticalGradient(
            0f to Color(0xFFE07A6C).copy(alpha = a),
            1f to Color(0xFFC4554A).copy(alpha = a),
        )
    }
}

private fun specularTop(tone: GlassTone): Float = when (tone) {
    GlassTone.Mint, GlassTone.Danger -> 0.34f
    else -> 0.55f
}

/** 左上角一团柔和白光，模拟光源。 */
private fun DrawScope.drawRadialLight(size: Size, tone: GlassTone) {
    val strength = if (tone == GlassTone.Mint || tone == GlassTone.Danger) 0.22f else 0.34f
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color.White.copy(alpha = strength),
            1f to Color.Transparent,
            center = Offset(size.width * 0.16f, -size.height * 0.10f),
            radius = size.width * 0.85f,
        ),
        radius = size.width * 0.85f,
        center = Offset(size.width * 0.16f, -size.height * 0.10f),
    )
}

/* ───────────────────────── 按压反馈 ───────────────────────── */

/**
 * 跟手高光 + 弹簧回弹。移植自 参考项目 / AndroidLiquidGlass：
 * 按下时整块轻微缩小，一团白色高光跟着手指；抬起回弹。
 * API < 33 退化成常量白色叠加，不会崩。
 */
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
                    Color.White.copy(0.06f * progress * intensity),
                    blendMode = BlendMode.Plus,
                )
                shader.apply {
                    val highlightPosition = position(size, positionAnimation.value)
                    setFloatUniform("size", size.width, size.height)
                    setColorUniform("color", Color.White.copy(0.18f * progress * intensity).toArgb())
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
                    Color.White.copy(0.22f * progress * intensity),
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

@Composable
internal fun rememberInteractiveHighlight(
    intensity: Float = 1f,
    radiusMultiplier: Float = 1.5f,
): InteractiveHighlight {
    val scope = rememberCoroutineScope()
    return androidx.compose.runtime.remember(scope, intensity, radiusMultiplier) {
        InteractiveHighlight(scope, intensity = intensity, radiusMultiplier = radiusMultiplier)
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

/* ───────────────────────── 图标 ───────────────────────── */

/** App 内所有图标（线性、单色、同一线宽），替代 emoji，保证全局统一。 */
enum class GlassIcon {
    Sparkles, Image, List, Gear, Refresh, ChevronRight, ChevronDown, ArrowLeft,
    Plus, Check, Close, Heart, Download, Upload, Phone, Ticket, Globe, Folder,
    Server, Copy, Trash, Link, Power, Play, Clock, Lock, User, Wifi, Book,
}

@Composable
fun GlassIconView(
    icon: GlassIcon,
    modifier: Modifier = Modifier,
    tint: Color = GlassColors.InkSoft,
    filled: Boolean = false,
) {
    androidx.compose.foundation.Canvas(modifier.size(22.dp)) {
        val side = size.minDimension
        val stroke = Stroke(width = side * 0.086f, cap = StrokeCap.Round)
        val path = Path()
        fun p(x: Float, y: Float) = Offset(x * side, y * side)

        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            path.moveTo(x1 * side, y1 * side)
            path.lineTo(x2 * side, y2 * side)
        }

        fun arcPath(
            cx: Float, cy: Float, r: Float, start: Float, sweep: Float,
        ) {
            path.addArc(
                Rect(
                    Offset((cx - r) * side, (cy - r) * side),
                    Size(2 * r * side, 2 * r * side),
                ),
                start, sweep,
            )
        }

        when (icon) {
            GlassIcon.Sparkles -> {
                // 四角星
                path.moveTo(0.50f * side, 0.10f * side)
                path.cubicTo(0.56f * side, 0.38f * side, 0.62f * side, 0.44f * side, 0.90f * side, 0.50f * side)
                path.cubicTo(0.62f * side, 0.56f * side, 0.56f * side, 0.62f * side, 0.50f * side, 0.90f * side)
                path.cubicTo(0.44f * side, 0.62f * side, 0.38f * side, 0.56f * side, 0.10f * side, 0.50f * side)
                path.cubicTo(0.38f * side, 0.44f * side, 0.44f * side, 0.38f * side, 0.50f * side, 0.10f * side)
                path.close()
                drawPath(path, color = tint, style = if (filled) Stroke(0f) else stroke)
                if (filled) drawPath(path, color = tint)
            }

            GlassIcon.Image -> {
                val r = 0.16f
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.12f, 0.16f), p(0.88f, 0.84f)),
                        androidx.compose.ui.geometry.CornerRadius(r * side),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.075f, center = p(0.34f, 0.36f))
                path.reset()
                path.moveTo(0.16f * side, 0.74f * side)
                path.lineTo(0.38f * side, 0.50f * side)
                path.lineTo(0.55f * side, 0.66f * side)
                path.lineTo(0.67f * side, 0.54f * side)
                path.lineTo(0.86f * side, 0.74f * side)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.List -> {
                listOf(0.24f, 0.44f, 0.64f, 0.84f).forEach { y ->
                    drawCircle(tint, radius = side * 0.035f, center = p(0.18f, y))
                    line(0.34f, y, 0.86f, y)
                }
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Book -> {
                // 合上的书：圆角封面 + 左侧书脊 + 两道标题线
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.16f, 0.14f), p(0.84f, 0.86f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.10f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                path.reset()
                line(0.34f, 0.14f, 0.34f, 0.86f)
                line(0.46f, 0.34f, 0.74f, 0.34f)
                line(0.46f, 0.46f, 0.74f, 0.46f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Gear -> {
                // 齿轮：厚圆环（中间镂空）+ 8 个“短粗”圆角齿，齿与环之间留缝。
                // 旧画法是“细长尖齿 + 大圆环”，看起来像太阳；这里齿长只有 0.10、
                // 宽 0.13，圆环半径收到 0.13，整体像齿轮而不是星芒。
                val c = p(0.5f, 0.5f)
                drawCircle(
                    tint,
                    radius = side * 0.13f,
                    center = c,
                    style = stroke,
                )
                val toothLength = side * 0.10f
                val toothWidth = side * 0.13f
                val toothInner = side * 0.20f
                repeat(8) { index ->
                    rotate(index * 45f, pivot = c) {
                        drawRoundRect(
                            color = tint,
                            topLeft = Offset(c.x - toothWidth / 2f, c.y - toothInner - toothLength),
                            size = Size(toothWidth, toothLength),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(toothWidth * 0.34f),
                        )
                    }
                }
            }

            GlassIcon.Refresh -> {
                arcPath(0.5f, 0.5f, 0.33f, 40f, 280f)
                drawPath(path, color = tint, style = stroke)
                path.reset()
                path.moveTo(0.62f * side, 0.12f * side)
                path.lineTo(0.80f * side, 0.20f * side)
                path.lineTo(0.62f * side, 0.28f * side)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.ChevronRight -> {
                line(0.40f, 0.26f, 0.64f, 0.5f)
                line(0.64f, 0.5f, 0.40f, 0.74f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.ChevronDown -> {
                line(0.26f, 0.42f, 0.5f, 0.64f)
                line(0.5f, 0.64f, 0.74f, 0.42f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.ArrowLeft -> {
                line(0.20f, 0.5f, 0.82f, 0.5f)
                line(0.20f, 0.5f, 0.42f, 0.28f)
                line(0.20f, 0.5f, 0.42f, 0.72f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Plus -> {
                line(0.5f, 0.22f, 0.5f, 0.78f)
                line(0.22f, 0.5f, 0.78f, 0.5f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Check -> {
                line(0.22f, 0.52f, 0.42f, 0.72f)
                line(0.42f, 0.72f, 0.78f, 0.30f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Close -> {
                line(0.28f, 0.28f, 0.72f, 0.72f)
                line(0.72f, 0.28f, 0.28f, 0.72f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Heart -> {
                path.moveTo(0.5f * side, 0.82f * side)
                path.cubicTo(0.16f * side, 0.58f * side, 0.10f * side, 0.34f * side, 0.30f * side, 0.24f * side)
                path.cubicTo(0.42f * side, 0.18f * side, 0.48f * side, 0.28f * side, 0.5f * side, 0.34f * side)
                path.cubicTo(0.52f * side, 0.28f * side, 0.58f * side, 0.18f * side, 0.70f * side, 0.24f * side)
                path.cubicTo(0.90f * side, 0.34f * side, 0.84f * side, 0.58f * side, 0.5f * side, 0.82f * side)
                path.close()
                if (filled) drawPath(path, color = tint) else drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Download -> {
                line(0.5f, 0.18f, 0.5f, 0.62f)
                line(0.5f, 0.62f, 0.30f, 0.42f)
                line(0.5f, 0.62f, 0.70f, 0.42f)
                drawPath(path, color = tint, style = stroke)
                path.reset()
                arcPath(0.5f, 0.72f, 0.28f, 20f, 140f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Upload -> {
                line(0.5f, 0.62f, 0.5f, 0.18f)
                line(0.5f, 0.18f, 0.30f, 0.38f)
                line(0.5f, 0.18f, 0.70f, 0.38f)
                drawPath(path, color = tint, style = stroke)
                path.reset()
                arcPath(0.5f, 0.72f, 0.28f, 20f, 140f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Phone -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.28f, 0.10f), p(0.72f, 0.90f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.14f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.045f, center = p(0.5f, 0.78f))
            }

            GlassIcon.Ticket -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.12f, 0.24f), p(0.88f, 0.76f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.12f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                line(0.62f, 0.30f, 0.62f, 0.70f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Globe -> {
                drawCircle(tint, radius = side * 0.36f, center = p(0.5f, 0.5f), style = stroke)
                path.addOval(Rect(p(0.32f, 0.14f), p(0.68f, 0.86f)))
                drawPath(path, color = tint, style = stroke)
                line(0.14f, 0.5f, 0.86f, 0.5f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Folder -> {
                path.moveTo(0.12f * side, 0.30f * side)
                path.lineTo(0.42f * side, 0.30f * side)
                path.lineTo(0.50f * side, 0.38f * side)
                path.lineTo(0.88f * side, 0.38f * side)
                path.lineTo(0.88f * side, 0.78f * side)
                path.lineTo(0.12f * side, 0.78f * side)
                path.close()
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Server -> {
                repeat(2) { index ->
                    val top = 0.18f + index * 0.36f
                    path.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            Rect(p(0.14f, top), p(0.86f, top + 0.28f)),
                            androidx.compose.ui.geometry.CornerRadius(side * 0.08f),
                        )
                    )
                    drawPath(path, color = tint, style = stroke)
                    drawCircle(tint, radius = side * 0.035f, center = p(0.28f, top + 0.14f))
                    path.reset()
                }
            }

            GlassIcon.Copy -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.16f, 0.16f), p(0.62f, 0.66f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.10f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                path.reset()
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.38f, 0.36f), p(0.84f, 0.86f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.10f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Trash -> {
                line(0.16f, 0.26f, 0.84f, 0.26f)
                line(0.40f, 0.26f, 0.44f, 0.16f)
                line(0.60f, 0.26f, 0.56f, 0.16f)
                drawPath(path, color = tint, style = stroke)
                path.reset()
                path.moveTo(0.24f * side, 0.34f * side)
                path.lineTo(0.30f * side, 0.86f * side)
                path.lineTo(0.70f * side, 0.86f * side)
                path.lineTo(0.76f * side, 0.34f * side)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Link -> {
                arcPath(0.38f, 0.5f, 0.20f, 130f, 100f)
                drawPath(path, color = tint, style = stroke)
                path.reset()
                arcPath(0.62f, 0.5f, 0.20f, -50f, 100f)
                drawPath(path, color = tint, style = stroke)
                line(0.42f, 0.5f, 0.58f, 0.5f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Power -> {
                arcPath(0.5f, 0.54f, 0.31f, 110f, 320f)
                drawPath(path, color = tint, style = stroke)
                line(0.5f, 0.12f, 0.5f, 0.46f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Play -> {
                path.moveTo(0.32f * side, 0.20f * side)
                path.lineTo(0.82f * side, 0.50f * side)
                path.lineTo(0.32f * side, 0.80f * side)
                path.close()
                drawPath(path, color = tint, style = if (filled) Stroke(0f) else stroke)
            }

            GlassIcon.Clock -> {
                drawCircle(tint, radius = side * 0.34f, center = p(0.5f, 0.5f), style = stroke)
                line(0.5f, 0.5f, 0.5f, 0.28f)
                line(0.5f, 0.5f, 0.66f, 0.58f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Lock -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.22f, 0.44f), p(0.78f, 0.86f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.10f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                path.reset()
                arcPath(0.5f, 0.42f, 0.17f, 180f, 180f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.User -> {
                drawCircle(tint, radius = side * 0.16f, center = p(0.5f, 0.34f), style = stroke)
                path.reset()
                arcPath(0.5f, 0.92f, 0.30f, 200f, 140f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Wifi -> {
                arcPath(0.5f, 0.72f, 0.34f, 210f, 120f)
                drawPath(path, color = tint, style = stroke)
                path.reset()
                arcPath(0.5f, 0.72f, 0.21f, 210f, 120f)
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.05f, center = p(0.5f, 0.72f))
            }
        }
    }
}

/** 带底色圆角方块的小图标（管理页分组行、卡片头图等）。 */
@Composable
fun GlassIconTile(
    icon: GlassIcon,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    tint: Color = GlassColors.MintDeep,
    background: Color = Color(0xFFE4F5EC),
) {
    Box(
        modifier
            .size(size)
            .then(
                Modifier.liquidGlass(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(size / 3),
                    tone = GlassTone.Frost,
                    elevation = 2.dp,
                )
            ),
    ) {
        // 淡色底 + 图标（clip/drawBehind 是 Modifier 扩展，必须挂在 Modifier 链上）
        androidx.compose.foundation.layout.Box(
            Modifier
                .matchParentSize()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(size / 3))
                .drawBehind { drawRect(background.copy(alpha = 0.75f)) },
        )
        androidx.compose.foundation.layout.Box(Modifier.matchParentSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            GlassIconView(icon, Modifier.size(size * 0.52f), tint = tint)
        }
    }
}

/** 统一的小箭头（列表右侧）。 */
@Composable
fun GlassChevron(modifier: Modifier = Modifier, tint: Color = GlassColors.InkFaint, down: Boolean = false) {
    GlassIconView(
        if (down) GlassIcon.ChevronDown else GlassIcon.ChevronRight,
        modifier.size(16.dp),
        tint = tint,
    )
}
