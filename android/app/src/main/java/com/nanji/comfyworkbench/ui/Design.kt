package com.nanji.comfyworkbench.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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

/**
 * 方案 B「秩序与轻盈」统一色板（iOS 原生分组），支持浅色 / 深色两套语义色。
 *
 * 浅色值保持原样；深色值由 [setDark] 切换，所有属性都是 getter，Compose 读取时会
 * 订阅内部状态并在切换主题时自动重组。
 *
 * 旧字段（Mint / MintDeep / PageTop…）保留为语义别名，降低旧调用点迁移成本；
 * 新界面优先用 Blue / Surface / Bg / Label 这套明确命名。
 */
object GlassColors {
    private val darkState = androidx.compose.runtime.mutableStateOf(false)
    val isDark: Boolean get() = darkState.value

    fun setDark(dark: Boolean) {
        if (darkState.value != dark) darkState.value = dark
    }

    private fun pick(light: Color, dark: Color): Color = if (isDark) dark else light

    val Ink: Color get() = pick(Color(0xFF111114), Color(0xFFF2F2F7))
    val InkSoft: Color get() = pick(Color(0xFF62626A), Color(0xFFA1A1AA))
    val InkFaint: Color get() = pick(Color(0xFF92929A), Color(0xFF7C7C86))

    val Blue: Color get() = pick(Color(0xFF0A7CFF), Color(0xFF3D9BFF))
    val BlueDeep: Color get() = pick(Color(0xFF0067E6), Color(0xFF66B6FF))
    val BlueSoft: Color get() = pick(Color(0xFFE9F3FF), Color(0xFF152A44))

    /** 旧绿色主色字段统一映射到蓝色主色。 */
    val Mint: Color get() = Blue
    val MintDeep: Color get() = BlueDeep
    val MintLight: Color get() = Color(0xFF66B6FF)
    val Cyan: Color get() = Color(0xFF55B5F2)
    val Peach: Color get() = Color(0xFFFFB46B)

    val Green: Color get() = pick(Color(0xFF2DB65C), Color(0xFF34C759))
    val GreenSoft: Color get() = pick(Color(0xFFE9F8EE), Color(0xFF17331F))
    val Danger: Color get() = pick(Color(0xFFFF453A), Color(0xFFFF5B50))
    val RedSoft: Color get() = pick(Color(0xFFFFF0EF), Color(0xFF3A1E1C))
    val Ok: Color get() = Green
    val Warn: Color get() = pick(Color(0xFFF08B21), Color(0xFFFF9F0A))
    val OrangeSoft: Color get() = pick(Color(0xFFFFF3E5), Color(0xFF3A2A16))
    val Info: Color get() = Blue
    val Purple: Color get() = pick(Color(0xFF625BF6), Color(0xFF8B85FF))
    val PurpleSoft: Color get() = pick(Color(0xFFEEEDFF), Color(0xFF24224A))

    val Surface: Color get() = pick(Color(0xFFFFFFFF), Color(0xFF1C1C1E))
    val Surface2: Color get() = pick(Color(0xFFF7F7FA), Color(0xFF242428))
    val Surface3: Color get() = pick(Color(0xFFECECF0), Color(0xFF303036))
    val Bg: Color get() = pick(Color(0xFFF2F2F7), Color(0xFF0F0F12))
    val Line: Color get() = pick(Color(0x243C3C43), Color(0x2EFFFFFF))
    val LineStrong: Color get() = pick(Color(0x383C3C43), Color(0x47FFFFFF))

    /** 页面底色（和 Background.kt 保持一致）。 */
    val PageTop: Color get() = pick(Color(0xFFF8F8FC), Color(0xFF17171B))
    val PageMid: Color get() = Bg
    val PageBottom: Color get() = Bg

    /* ── 语义补充：替代原先散落在页面里的硬编码色值 ── */

    /** 中性按钮/图标底（原 #EFEFF3）。 */
    val Fill: Color get() = pick(Color(0xFFEFEFF3), Color(0xFF2E2E33))
    val FillStrong: Color get() = pick(Color(0xFFE9E9EE), Color(0xFF35353B))

    /** 底部弹层（ModalBottomSheet）底色 / 遮罩 / 拖拽条。 */
    val Sheet: Color get() = pick(Color(0xFFF8F8FB), Color(0xFF1C1C20))
    val Scrim: Color get() = pick(Color(0x61101218), Color(0x99000000))
    val Handle: Color get() = pick(Color(0xFFC7C7CC), Color(0xFF4A4A52))

    /** 深灰正文（原 #383840 / #44444C）。 */
    val TextStrong: Color get() = pick(Color(0xFF383840), Color(0xFFE5E5EA))

    /** 进度条轨道（原 #E8EDF5 / #E4E4E9）。 */
    val Track: Color get() = pick(Color(0xFFE8EDF5), Color(0xFF2E3038))

    /** 输入框占位符（原 #A0A0A8）。 */
    val Placeholder: Color get() = pick(Color(0xFFA0A0A8), Color(0xFF7E7E88))

    /** 选中胶囊底（原黑底白字，深色下反转为浅底深字）。 */
    val ChipSelectedBg: Color get() = pick(Color(0xFF111114), Color(0xFFE5E5EA))
    val ChipSelectedFg: Color get() = pick(Color(0xFFFFFFFF), Color(0xFF111114))

    /** 分段控件滑块（原纯白）。 */
    val SegmentPill: Color get() = pick(Color(0xFFFFFFFF), Color(0xFF3A3A40))

    /** 开关关闭轨道（原 #D1D1D6）。 */
    val SwitchOff: Color get() = pick(Color(0xFFD1D1D6), Color(0xFF3A3A40))

    /** 玻璃磨砂表面渐变（浅色近白，深色近表面灰）。 */
    val FrostTop: Color get() = pick(Color(0xFFFFFFFF), Color(0xFF232327))
    val FrostBottom: Color get() = pick(Color(0xFFFDFDFF), Color(0xFF1C1C20))

    /** 彩色语义文字（浅色深字，深色亮字）。 */
    val WarnInk: Color get() = pick(Color(0xFF91530D), Color(0xFFFFB454))
    val OkInk: Color get() = pick(Color(0xFF167C3B), Color(0xFF4CD97B))
    val DangerInk: Color get() = pick(Color(0xFFC62D25), Color(0xFFFF6961))
    val PurpleInk: Color get() = pick(Color(0xFF5149D2), Color(0xFFA9A4FF))
    val BlueInk: Color get() = pick(Color(0xFF174B96), Color(0xFF8CC4FF))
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
): Modifier {
    // 方案 B 的卡片/按钮表面：纯白或系统浅灰 + 1dp 细描边 + 很克制的投影。
    // 旧 liquidGlass 的镜面高光/极光在黑底之外已经不符合 iOS 分组语言，这里
    // 保留函数签名（很多公共组件仍在调用），只替换表面材质。
    val surfaceBrush = when (tone) {
        GlassTone.Frost -> Brush.verticalGradient(
            0f to GlassColors.FrostTop.copy(alpha = 0.99f * bodyAlpha),
            1f to GlassColors.FrostBottom.copy(alpha = 0.99f * bodyAlpha),
        )
        GlassTone.Clear -> Brush.verticalGradient(
            0f to GlassColors.Surface2.copy(alpha = bodyAlpha),
            1f to GlassColors.Surface2.copy(alpha = bodyAlpha),
        )
        GlassTone.Mint -> Brush.linearGradient(
            0f to Color(0xFF3D9BFF),
            0.55f to GlassColors.Blue,
            1f to Color(0xFF0060DE),
        )
        GlassTone.Danger -> Brush.linearGradient(
            0f to Color(0xFFFF5B50),
            1f to GlassColors.Danger,
        )
    }
    val borderColor = when (tone) {
        GlassTone.Frost -> GlassColors.Line.copy(alpha = 0.55f * borderAlpha)
        GlassTone.Clear -> GlassColors.Line.copy(alpha = 0.45f * borderAlpha)
        GlassTone.Mint, GlassTone.Danger -> Color.Transparent
    }
    val shadowElevation = when {
        elevation <= 0.dp -> 0.dp
        tone == GlassTone.Mint || tone == GlassTone.Danger -> (elevation * 0.45f).coerceAtMost(10.dp)
        else -> (elevation * 0.34f).coerceAtMost(6.dp)
    }
    return this
        .shadow(
            elevation = shadowElevation,
            shape = shape,
            clip = false,
            ambientColor = Color(0x14141C28),
            spotColor = Color(0x1F141C28),
        )
        .clip(shape)
        .background(surfaceBrush, shape)
        .border(width = 1.dp, color = borderColor, shape = shape)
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
    Search, Shield, Users, Info, Switch, Logout, Terminal, More, Edit, Eye, EyeOff,
    Cpu, Drive, Bolt, Dice,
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
                // 顺时针圆弧 + 右上角实心箭头（24 栅格素材坐标）；弧线与箭头面连成一体，避免旧箭头两条线分叉。
                val k = side / 24f
                drawArc(
                    color = tint,
                    startAngle = 17f,
                    sweepAngle = 298f,
                    useCenter = false,
                    topLeft = Offset(5f * k, 5f * k),
                    size = Size(14f * k, 14f * k),
                    style = Stroke(width = side * 0.086f),
                )
                path.reset()
                path.moveTo(16.22f * k, 7.78f * k)
                path.lineTo(13f * k, 11f * k)
                path.lineTo(20f * k, 11f * k)
                path.lineTo(20f * k, 4f * k)
                path.lineTo(17.65f * k, 6.35f * k)
                path.close()
                drawPath(path, color = tint)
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

            GlassIcon.Search -> {
                drawCircle(tint, radius = side * 0.25f, center = p(0.43f, 0.43f), style = stroke)
                line(0.62f, 0.62f, 0.85f, 0.85f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Shield -> {
                path.moveTo(0.50f * side, 0.10f * side)
                path.lineTo(0.82f * side, 0.22f * side)
                path.lineTo(0.82f * side, 0.50f * side)
                path.cubicTo(0.82f * side, 0.70f * side, 0.68f * side, 0.82f * side, 0.50f * side, 0.90f * side)
                path.cubicTo(0.32f * side, 0.82f * side, 0.18f * side, 0.70f * side, 0.18f * side, 0.50f * side)
                path.lineTo(0.18f * side, 0.22f * side)
                path.close()
                drawPath(path, color = tint, style = stroke)
                path.reset()
                line(0.35f, 0.50f, 0.46f, 0.62f)
                line(0.46f, 0.62f, 0.66f, 0.39f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Users -> {
                drawCircle(tint, radius = side * 0.14f, center = p(0.36f, 0.34f), style = stroke)
                path.reset()
                arcPath(0.36f, 0.84f, 0.27f, 200f, 140f)
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.11f, center = p(0.68f, 0.38f), style = stroke)
                path.reset()
                arcPath(0.68f, 0.80f, 0.21f, 205f, 130f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Info -> {
                drawCircle(tint, radius = side * 0.36f, center = p(0.5f, 0.5f), style = stroke)
                line(0.50f, 0.44f, 0.50f, 0.70f)
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.04f, center = p(0.50f, 0.31f))
            }

            GlassIcon.Switch -> {
                line(0.16f, 0.36f, 0.80f, 0.36f)
                line(0.80f, 0.36f, 0.66f, 0.22f)
                line(0.80f, 0.36f, 0.66f, 0.50f)
                line(0.84f, 0.64f, 0.20f, 0.64f)
                line(0.20f, 0.64f, 0.34f, 0.50f)
                line(0.20f, 0.64f, 0.34f, 0.78f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Logout -> {
                line(0.34f, 0.16f, 0.20f, 0.16f)
                line(0.20f, 0.16f, 0.20f, 0.84f)
                line(0.20f, 0.84f, 0.34f, 0.84f)
                line(0.42f, 0.50f, 0.86f, 0.50f)
                line(0.86f, 0.50f, 0.70f, 0.34f)
                line(0.86f, 0.50f, 0.70f, 0.66f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Terminal -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.12f, 0.16f), p(0.88f, 0.84f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.12f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                path.reset()
                line(0.28f, 0.38f, 0.42f, 0.50f)
                line(0.42f, 0.50f, 0.28f, 0.62f)
                line(0.50f, 0.62f, 0.70f, 0.62f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.More -> {
                drawCircle(tint, radius = side * 0.055f, center = p(0.22f, 0.5f))
                drawCircle(tint, radius = side * 0.055f, center = p(0.5f, 0.5f))
                drawCircle(tint, radius = side * 0.055f, center = p(0.78f, 0.5f))
            }

            GlassIcon.Edit -> {
                line(0.22f, 0.78f, 0.30f, 0.58f)
                line(0.30f, 0.58f, 0.68f, 0.20f)
                line(0.68f, 0.20f, 0.80f, 0.32f)
                line(0.80f, 0.32f, 0.42f, 0.70f)
                line(0.42f, 0.70f, 0.22f, 0.78f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Eye -> {
                path.moveTo(0.12f * side, 0.50f * side)
                path.cubicTo(0.28f * side, 0.24f * side, 0.72f * side, 0.24f * side, 0.88f * side, 0.50f * side)
                path.cubicTo(0.72f * side, 0.76f * side, 0.28f * side, 0.76f * side, 0.12f * side, 0.50f * side)
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.11f, center = p(0.5f, 0.5f), style = stroke)
            }

            GlassIcon.EyeOff -> {
                line(0.16f, 0.16f, 0.84f, 0.84f)
                path.moveTo(0.12f * side, 0.50f * side)
                path.cubicTo(0.24f * side, 0.30f * side, 0.46f * side, 0.24f * side, 0.64f * side, 0.30f * side)
                path.moveTo(0.88f * side, 0.50f * side)
                path.cubicTo(0.78f * side, 0.68f * side, 0.58f * side, 0.76f * side, 0.40f * side, 0.72f * side)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Cpu -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.28f, 0.28f), p(0.72f, 0.72f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.08f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                line(0.40f, 0.14f, 0.40f, 0.28f); line(0.60f, 0.14f, 0.60f, 0.28f)
                line(0.40f, 0.72f, 0.40f, 0.86f); line(0.60f, 0.72f, 0.60f, 0.86f)
                line(0.14f, 0.40f, 0.28f, 0.40f); line(0.14f, 0.60f, 0.28f, 0.60f)
                line(0.72f, 0.40f, 0.86f, 0.40f); line(0.72f, 0.60f, 0.86f, 0.60f)
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Drive -> {
                line(0.18f, 0.28f, 0.82f, 0.28f)
                line(0.18f, 0.28f, 0.10f, 0.62f)
                line(0.82f, 0.28f, 0.90f, 0.62f)
                line(0.10f, 0.62f, 0.90f, 0.62f)
                line(0.18f, 0.62f, 0.22f, 0.78f)
                line(0.82f, 0.62f, 0.78f, 0.78f)
                line(0.22f, 0.78f, 0.78f, 0.78f)
                drawPath(path, color = tint, style = stroke)
                drawCircle(tint, radius = side * 0.035f, center = p(0.30f, 0.70f))
                drawCircle(tint, radius = side * 0.035f, center = p(0.42f, 0.70f))
            }

            GlassIcon.Bolt -> {
                path.moveTo(0.56f * side, 0.10f * side)
                path.lineTo(0.24f * side, 0.54f * side)
                path.lineTo(0.47f * side, 0.54f * side)
                path.lineTo(0.42f * side, 0.90f * side)
                path.lineTo(0.76f * side, 0.44f * side)
                path.lineTo(0.53f * side, 0.44f * side)
                path.close()
                drawPath(path, color = tint, style = stroke)
            }

            GlassIcon.Dice -> {
                path.addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        Rect(p(0.16f, 0.16f), p(0.84f, 0.84f)),
                        androidx.compose.ui.geometry.CornerRadius(side * 0.14f),
                    )
                )
                drawPath(path, color = tint, style = stroke)
                listOf(0.33f to 0.33f, 0.67f to 0.33f, 0.5f to 0.5f, 0.33f to 0.67f, 0.67f to 0.67f).forEach { (x, y) ->
                    drawCircle(tint, radius = side * 0.045f, center = p(x, y))
                }
            }
        }
    }
}

/** 带底色圆角方块的小图标（设置行、卡片头图等）。 */
@Composable
fun GlassIconTile(
    icon: GlassIcon,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    tint: Color = GlassColors.Blue,
    background: Color = GlassColors.BlueSoft,
) {
    Box(
        modifier
            .size(size)
            .background(background, androidx.compose.foundation.shape.RoundedCornerShape(size / 3)),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        GlassIconView(icon, Modifier.size(size * 0.52f), tint = tint)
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
