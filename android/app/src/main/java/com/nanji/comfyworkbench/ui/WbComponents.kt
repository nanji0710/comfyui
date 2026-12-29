package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/* ───────────────────────── 按钮 ───────────────────────── */

/**
 * 方案 B 的统一按钮：圆角矩形 + 蓝色主按钮 / 浅灰次按钮 / 红色危险按钮。
 */
@Composable
fun WbButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
    danger: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val highlight = rememberInteractiveHighlight()
    val shape = RoundedCornerShape(14.dp)
    val tone = when {
        danger -> WbTone.Danger
        filled -> WbTone.Primary
        else -> WbTone.Subtle
    }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .liquidGlass(shape = shape, tone = tone, elevation = if (filled) 8.dp else 2.dp)
            .graphicsLayer {
                val scale = lerp(1f, 0.975f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content,
    )
}

/** 纯图标按钮（44dp 圆形玻璃按钮）：返回、刷新、搜索、关闭等。 */
@Composable
fun WbIconButton(
    icon: WbIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = WbColors.Ink,
    size: Dp = 44.dp,
    contentDescription: String? = null,
) {
    val highlight = rememberInteractiveHighlight(intensity = 0.7f)
    Box(
        modifier
            .size(size)
            .wbPressScale(highlight, grow = true, amount = 0.05f)
            .wbLiquidGlass(CircleShape, elevation = 8.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription?.let { this.contentDescription = it } }
            .then(highlight.modifier)
            .then(highlight.gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        WbIconView(icon, Modifier.size(size * 0.5f), tint = tint)
    }
}

/** 刷新图标按钮（可显示加载圈），用于各页大标题右侧，圆形玻璃材质。 */
@Composable
fun CircleRefreshButton(
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "刷新",
) {
    val highlight = rememberInteractiveHighlight(intensity = 0.7f)
    Box(
        modifier
            .size(44.dp)
            .wbPressScale(highlight, grow = true, amount = 0.05f)
            .wbLiquidGlass(CircleShape, elevation = 8.dp)
            .clickable(enabled = !loading, interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .then(highlight.modifier)
            .then(highlight.gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp, color = WbColors.Blue)
        } else {
            WbIconView(WbIcon.Refresh, Modifier.size(22.dp), tint = WbColors.BlueDeep)
        }
    }
}

/* ───────────────────────── 胶囊（标签/筛选） ───────────────────────── */

@Composable
fun WbChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    leadingIcon: WbIcon? = null,
    enabled: Boolean = true,
    role: Role? = null,
    onClick: () -> Unit,
) {
    val highlight = rememberInteractiveHighlight()
    val shape = RoundedCornerShape(12.dp)
    val base = if (selected) {
        modifier
            .heightIn(min = 44.dp)
            .background(WbColors.BlueSoft, shape)
            .border(1.dp, WbColors.Blue.copy(alpha = 0.42f), shape)
    } else {
        modifier
            .heightIn(min = 44.dp)
            .liquidGlass(shape = shape, tone = WbTone.Surface, elevation = 2.dp)
    }
    Row(
        base
            .graphicsLayer {
                val scale = lerp(1f, 0.97f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (role != null) {
                    Modifier.selectable(
                        selected = selected,
                        interactionSource = null,
                        indication = null,
                        enabled = enabled,
                        role = role,
                        onClick = onClick,
                    )
                } else {
                    Modifier.clickable(
                        enabled = enabled,
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                }
            )
            .alpha(if (enabled) 1f else 0.5f)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            WbIconView(
                leadingIcon,
                Modifier.size(14.dp),
                tint = if (selected) WbColors.BlueDeep else WbColors.InkSoft,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) WbColors.BlueDeep else WbColors.InkSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 图库筛选胶囊：选中为黑底白字，未选中为白底描边（方案 B 画廊）。 */
@Composable
fun IosFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: WbIcon? = null,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .heightIn(min = 44.dp)
            .then(
                if (selected) {
                    Modifier.background(WbColors.ChipSelectedBg, shape)
                } else {
                    Modifier
                        .background(WbColors.Surface.copy(alpha = 0.9f), shape)
                        .border(1.dp, WbColors.Line, shape)
                }
            )
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (leadingIcon != null) {
            WbIconView(
                leadingIcon,
                Modifier.size(14.dp),
                tint = if (selected) WbColors.ChipSelectedFg else WbColors.InkSoft,
                filled = selected && leadingIcon == WbIcon.Heart,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = if (selected) WbColors.ChipSelectedFg else WbColors.InkSoft,
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 分段控件 ───────────────────────── */

@Composable
fun WbSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glass: Boolean = false,
) {
    if (options.isEmpty()) return
    val dark = WbColors.isDark
    val containerShape = RoundedCornerShape(50.dp)
    val pillShape = RoundedCornerShape(50.dp)
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val pillProgress by animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
        label = "segment",
    )
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .height(44.dp)
            .then(
                if (glass) {
                    Modifier
                        .background(
                            if (dark) Color(0xFF121212).copy(alpha = 0.28f)
                            else Color.White.copy(alpha = 0.36f),
                            containerShape,
                        )
                        .border(
                            1.dp,
                            if (dark) Color.White.copy(alpha = 0.16f)
                            else Color.White.copy(alpha = 0.62f),
                            containerShape,
                        )
                } else {
                    Modifier
                        .background(WbColors.Surface, containerShape)
                        .border(1.dp, WbColors.Line, containerShape)
                }
            )
            .alpha(if (enabled) 1f else 0.55f)
            .padding(if (glass) 4.dp else 3.dp),
    ) {
        val cell = (maxWidth) / options.size
        Box(
            Modifier
                .width(cell)
                .height(if (glass) 36.dp else 38.dp)
                .graphicsLayer { translationX = cell.toPx() * pillProgress }
                .shadow(
                    if (glass) 1.dp else 0.dp,
                    pillShape,
                    clip = false,
                    ambientColor = Color(0x29181E2A),
                    spotColor = Color(0x33181E2A),
                )
                .background(
                    when {
                        !glass -> WbColors.BlueSoft
                        // 深色玻璃分段：选中块用半透明白（与深色玻璃底同源），
                        // 不能用 92% 白实心圆，在深色底栏里会像一块突兀的白斑。
                        dark -> Color.White.copy(alpha = 0.18f)
                        else -> Color.White.copy(alpha = 0.92f)
                    },
                    pillShape,
                )
                .then(
                    when {
                        !glass -> Modifier.border(1.dp, WbColors.Blue.copy(alpha = 0.34f), pillShape)
                        glass && dark -> Modifier.border(1.dp, Color.White.copy(alpha = 0.18f), pillShape)
                        else -> Modifier
                    },
                ),
        )
        Row(Modifier.fillMaxWidth().height(if (glass) 36.dp else 38.dp)) {
            options.forEachIndexed { index, label ->
                val selected = index == safeIndex
                Box(
                    Modifier
                        .width(cell)
                        .height(if (glass) 36.dp else 38.dp)
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            interactionSource = null,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onSelect(index) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            selected -> WbColors.BlueDeep
                            glass && dark -> Color.White.copy(alpha = 0.86f)
                            else -> WbColors.InkSoft
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/* ───────────────────────── 刷新 ───────────────────────── */

@Composable
fun RefreshChip(
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDark: Boolean = false,
) {
    val shape = RoundedCornerShape(50)
    val ink = if (onDark) Color.White else WbColors.InkSoft
    Row(
        modifier
            .heightIn(min = 38.dp)
            .then(
                if (onDark) Modifier.background(Color.White.copy(alpha = 0.15f), shape)
                else Modifier.liquidGlass(shape = shape, tone = WbTone.Surface, elevation = 2.dp)
            )
            .clickable(enabled = !loading, interactionSource = null, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = if (onDark) Color.White else WbColors.Blue,
            )
        } else {
            WbIconView(WbIcon.Refresh, Modifier.size(14.dp), tint = ink)
        }
        Text(
            if (loading) "刷新中" else "刷新",
            style = MaterialTheme.typography.labelMedium,
            color = ink,
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 卡片 ───────────────────────── */

@Composable
fun WbCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    tone: WbTone = WbTone.Surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    // V3 暗房：内容卡片一律实底 + 1dp 细描边，投影/玻璃只留给悬浮控件。
    val shape = RoundedCornerShape(20.dp)
    val fill = if (tone == WbTone.Subtle) WbColors.Surface2 else WbColors.Surface
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, WbColors.Line, shape)
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = { onClick?.invoke() },
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                }
            )
            .padding(contentPadding),
        content = content,
    )
}

/* ───────────────────────── 输入框 ───────────────────────── */

/**
 * 输入框内部滚到内容顶部/底部后，剩余垂直手势留在输入框内，不再带动外层页面滚动。
 */
internal fun Modifier.containVerticalScroll(): Modifier = nestedScroll(object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(0f, available.y)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y)
})

/** iOS 风格输入框：白底圆角 + 细描边，聚焦时蓝色描边并加一圈淡蓝光晕。 */
@Composable
fun WbTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // 内部保留完整 TextFieldValue（选区/光标/输入法组合态）；只有外部真正替换了正文
    // （抽卡、词库选择、小黑盒导入等）才同步并重置光标。
    // 外部替换正文后光标放在开头，长提示词从顶部开始展示，不要定位到末尾。
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(text = value, selection = TextRange(0)))
    }
    // 记录最近一次本地输入发出的正文，区分「父级回写自己的输入」和「外部替换正文」，
    // 避免快速输入时被过期 value 回写导致光标跳回开头、文字顺序错乱。
    val pendingEmitted = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(value) {
        val pending = pendingEmitted[0]
        pendingEmitted[0] = null
        when {
            pending != null && pending == value -> Unit
            pending != null -> if (fieldValue.text != value) {
                // 父级过滤/改写了本次输入（如数字框过滤非法字符）：同步正文，光标放末尾。
                fieldValue = TextFieldValue(text = value, selection = TextRange(value.length))
            }
            value != fieldValue.text -> fieldValue = TextFieldValue(text = value, selection = TextRange(0))
        }
    }
    val shape = RoundedCornerShape(13.dp)
    val borderColor = when {
        focused -> WbColors.Blue
        else -> WbColors.LineStrong.copy(alpha = 0.55f)
    }
    val fieldBg = when {
        !enabled -> WbColors.Surface2
        else -> WbColors.Surface
    }
    Column(modifier.fillMaxWidth()) {
        if (label.isNotBlank()) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (focused) WbColors.BlueDeep else WbColors.InkSoft,
            )
            Spacer(Modifier.height(6.dp))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .background(fieldBg, shape)
                .border(if (focused) 1.5.dp else 1.dp, borderColor, shape)
                .containVerticalScroll()
                .padding(horizontal = 13.dp, vertical = 11.dp),
        ) {
            BasicTextField(
                value = fieldValue,
                onValueChange = { next ->
                    val textChanged = next.text != fieldValue.text
                    fieldValue = next
                    // 仅移动光标/选区不算本地改动，不能记成待回写，否则会误伤随后外部抽卡重置。
                    if (textChanged && next.text != value) {
                        pendingEmitted[0] = next.text
                        onValueChange(next.text)
                    }
                },
                enabled = enabled,
                interactionSource = interaction,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = if (enabled) WbColors.Ink else WbColors.InkSoft,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                ),
                cursorBrush = SolidColor(WbColors.Blue),
                keyboardOptions = keyboardOptions,
                visualTransformation = visualTransformation,
                singleLine = singleLine,
                minLines = if (singleLine) 1 else minLines,
                maxLines = if (singleLine) 1 else maxLines.coerceAtLeast(if (singleLine) 1 else minLines),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box {
                        if (fieldValue.text.isEmpty() && placeholder != null) {
                            Text(
                                placeholder,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                color = WbColors.Placeholder,
                            )
                        }
                        inner()
                    }
                },
            )
        }
    }
}

/* ───────────────────────── 开关 / 勾选 ───────────────────────── */

@Composable
fun WbSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val offset by animateDpAsState(
        targetValue = if (checked) 19.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 760f),
        label = "switch",
    )
    Box(
        modifier
            .width(50.dp)
            .height(31.dp)
            .clip(CircleShape)
            .background(if (checked) WbColors.Blue else WbColors.SwitchOff)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.5f)
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .padding(start = offset.coerceAtLeast(0.dp))
                .size(27.dp)
                .shadow(1.5.dp, CircleShape, clip = false)
                .background(Color.White, CircleShape),
        )
    }
}

@Composable
fun WbCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = CircleShape
    Box(
        modifier
            .size(24.dp)
            .background(if (checked) WbColors.Blue else WbColors.Surface, shape)
            .border(1.5.dp, if (checked) WbColors.Blue else WbColors.LineStrong, shape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) WbIconView(WbIcon.Check, Modifier.size(14.dp), tint = Color.White)
    }
}

/* ───────────────────────── 选择行 / 底部面板 ───────────────────────── */

@Composable
fun WbSelectRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier
                        .background(WbColors.BlueSoft, shape)
                        .border(1.dp, WbColors.Blue.copy(alpha = 0.4f), shape)
                } else {
                    Modifier
                        .liquidGlass(shape, WbTone.Surface, elevation = 1.dp)
                }
            )
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) WbColors.BlueDeep else WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) WbColors.BlueDeep.copy(alpha = 0.75f) else WbColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            WbIconView(WbIcon.Check, Modifier.size(16.dp), tint = WbColors.Blue)
        }
    }
}

@Composable
fun OptionSheet(
    title: String,
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    optionNotes: Map<String, String> = emptyMap(),
) {
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val visible = remember(options, query, optionNotes) {
        if (query.isBlank()) options else options.filter { option ->
            option.contains(query, ignoreCase = true) ||
                optionNotes[option]?.contains(query, ignoreCase = true) == true
        }
    }
    // 再次打开弹层时定位到已选项；输入搜索词时回到结果顶部
    LaunchedEffect(query, options, selected) {
        if (query.isNotBlank()) {
            listState.scrollToItem(0)
        } else {
            val selectedIndex = if (selected == null) -1 else options.indexOf(selected)
            if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
        }
    }
    // V3：选择类弹层统一走固定底部弹层，避免下滑误关；内部滚动只滚列表。
    WbBottomSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = WbColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${options.size} 项",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkFaint,
                )
            }
            if (options.size > 10) {
                Spacer(Modifier.height(10.dp))
                WbTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "",
                    placeholder = "搜索选项…",
                    singleLine = true,
                    modifier = Modifier.padding(horizontal = 16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                )
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible.size) { index ->
                    val option = visible[index]
                    WbSelectRow(
                        label = option,
                        selected = option == selected,
                        onClick = { onSelect(option); onDismiss() },
                        supporting = optionNotes[option]?.takeIf { it.isNotBlank() },
                    )
                }
                if (visible.isEmpty()) {
                    item {
                        Text(
                            "没有匹配的选项",
                            style = MaterialTheme.typography.bodySmall,
                            color = WbColors.InkFaint,
                            modifier = Modifier.padding(vertical = 18.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxChips: Int = 6,
    onMore: (() -> Unit)? = null,
) {
    if (options.size <= maxChips || onMore == null) {
        FlowRow(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                WbChip(
                    label = option,
                    selected = option == selected,
                    role = Role.RadioButton,
                    onClick = { onSelect(option) },
                )
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            WbButton(onClick = { onMore() }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    selected ?: "选择…",
                    style = MaterialTheme.typography.bodySmall,
                    color = WbColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                WbChevron(Modifier.size(14.dp))
            }
        }
    }
}

/* ───────────────────────── 弹窗 ───────────────────────── */

/**
 * 固定底部弹层：不响应下滑手势关闭，只能点按钮 / 返回键 / 遮罩关闭。
 *
 * Material3 ModalBottomSheet 自带把整个弹层往下拖的嵌套滚动手势，内容区滚到顶或
 * 内部再多一带就会把弹层收起；这里用同一套底色/圆角/拖拽条的 Dialog 实现，
 * 内部滚动只滚内容，不再联动整个弹层位移。
 */
@Composable
fun WbBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(WbColors.Scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
            Column(
                modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(WbColors.Sheet)
                    .pointerInput(Unit) {
                        // 阻止点击/滑动穿透到背后的遮罩层。
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent()
                            }
                        }
                    }
                    .navigationBarsPadding(),
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(WbColors.Handle))
                }
                content()
            }
        }
    }
}

@Composable
fun WbDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
    danger: Boolean = false,
) {
    // V3：确认一律使用单层固定底部面板，不做居中弹窗；返回/遮罩/取消均可关闭。
    WbBottomSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = WbColors.InkSoft,
            )
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WbButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    Text(dismissLabel, color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
                }
                WbButton(
                    onClick = onConfirm,
                    filled = true,
                    danger = danger,
                    modifier = Modifier.weight(1.15f),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    Text(
                        confirmLabel,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
fun WbDialogSurface(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 新建/编辑/重命名等轻量表单统一改成底部弹层，内部滚动不带动面板。
    WbBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            content()
            Spacer(Modifier.height(14.dp))
        }
    }
}

/* ───────────────────────── 批量选择操作栏按钮 ───────────────────────── */

/** 底部批量操作栏按钮（图库 / 提示词库共用同一套样式）。 */
@Composable
fun SelectAction(
    icon: WbIcon,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true,
    onDark: Boolean = false,
) {
    val contentColor = if (onDark) Color.White else WbColors.Ink
    val dangerColor = if (onDark) Color(0xFFFF8A80) else WbColors.Danger
    Row(
        modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(50))
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        WbIconView(
            icon,
            Modifier.size(16.dp),
            tint = (if (danger) dangerColor else contentColor).copy(alpha = if (enabled) 1f else 0.35f),
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = (if (danger) dangerColor else contentColor).copy(alpha = if (enabled) 1f else 0.35f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ───────────────────────── 可撤销 Snackbar ───────────────────────── */

/** V3 统一可撤销提示条：复制、收藏、保存等可逆操作在底部短暂展示，可点「撤销」恢复。 */
@Composable
fun WbSnackbar(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .wbLiquidGlass(shape, elevation = 18.dp, strong = true)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = WbColors.Ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (actionLabel != null && onAction != null) {
            Text(
                actionLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Blue,
                maxLines = 1,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onAction)
                    .padding(horizontal = 10.dp),
            )
        }
    }
}

/* ───────────────────────── 小文字 ───────────────────────── */

@Composable
fun WbSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
        fontWeight = FontWeight.SemiBold,
        color = WbColors.InkSoft,
        modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
fun WbHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
        color = WbColors.InkSoft,
        modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp),
    )
}
