package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
fun GlassButton(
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
        danger -> GlassTone.Danger
        filled -> GlassTone.Mint
        else -> GlassTone.Clear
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

/** 纯图标按钮（44dp 圆形白底）：返回、刷新、关闭等。 */
@Composable
fun GlassIconButton(
    icon: GlassIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = GlassColors.Ink,
    size: Dp = 44.dp,
    contentDescription: String? = null,
) {
    val highlight = rememberInteractiveHighlight()
    Box(
        modifier
            .size(size)
            .liquidGlass(CircleShape, GlassTone.Frost, elevation = 4.dp)
            .graphicsLayer {
                val scale = lerp(1f, 0.93f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription?.let { this.contentDescription = it } }
            .then(highlight.modifier)
            .then(highlight.gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        GlassIconView(icon, Modifier.size(size * 0.44f), tint = tint)
    }
}

/** 刷新图标按钮（可显示加载圈），用于各页大标题右侧。 */
@Composable
fun CircleRefreshButton(
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "刷新",
) {
    Box(
        modifier
            .size(44.dp)
            .liquidGlass(CircleShape, GlassTone.Frost, elevation = 4.dp)
            .clickable(enabled = !loading, interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = GlassColors.Blue)
        } else {
            GlassIconView(GlassIcon.Refresh, Modifier.size(20.dp), tint = GlassColors.InkSoft)
        }
    }
}

/* ───────────────────────── 胶囊（标签/筛选） ───────────────────────── */

@Composable
fun GlassChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    leadingIcon: GlassIcon? = null,
    enabled: Boolean = true,
    role: Role? = null,
    onClick: () -> Unit,
) {
    val highlight = rememberInteractiveHighlight()
    val shape = RoundedCornerShape(12.dp)
    val base = if (selected) {
        modifier
            .heightIn(min = 40.dp)
            .background(GlassColors.BlueSoft, shape)
            .border(1.dp, GlassColors.Blue.copy(alpha = 0.42f), shape)
    } else {
        modifier
            .heightIn(min = 40.dp)
            .liquidGlass(shape = shape, tone = GlassTone.Frost, elevation = 2.dp)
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
            GlassIconView(
                leadingIcon,
                Modifier.size(14.dp),
                tint = if (selected) GlassColors.BlueDeep else GlassColors.InkSoft,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) GlassColors.BlueDeep else GlassColors.InkSoft,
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
    leadingIcon: GlassIcon? = null,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .heightIn(min = 40.dp)
            .then(
                if (selected) {
                    Modifier.background(GlassColors.ChipSelectedBg, shape)
                } else {
                    Modifier
                        .background(GlassColors.Surface.copy(alpha = 0.9f), shape)
                        .border(1.dp, GlassColors.Line, shape)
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
            GlassIconView(
                leadingIcon,
                Modifier.size(14.dp),
                tint = if (selected) GlassColors.ChipSelectedFg else GlassColors.InkSoft,
                filled = selected && leadingIcon == GlassIcon.Heart,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = if (selected) GlassColors.ChipSelectedFg else GlassColors.InkSoft,
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 分段控件 ───────────────────────── */

@Composable
fun GlassSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val containerShape = RoundedCornerShape(12.dp)
    val pillShape = RoundedCornerShape(9.dp)
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val pillProgress by animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
        label = "segment",
    )
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .height(44.dp)
            .background(GlassColors.Surface3, containerShape)
            .padding(3.dp),
    ) {
        val cell = (maxWidth) / options.size
        Box(
            Modifier
                .width(cell)
                .height(38.dp)
                .graphicsLayer { translationX = cell.toPx() * pillProgress }
                .shadow(1.dp, pillShape, clip = false, ambientColor = Color(0x29181E2A), spotColor = Color(0x33181E2A))
                .background(GlassColors.SegmentPill, pillShape),
        )
        Row(Modifier.fillMaxWidth().height(38.dp)) {
            options.forEachIndexed { index, label ->
                val selected = index == safeIndex
                Box(
                    Modifier
                        .width(cell)
                        .height(38.dp)
                        .selectable(
                            selected = selected,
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
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) GlassColors.Ink else GlassColors.InkSoft,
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
    val ink = if (onDark) Color.White else GlassColors.InkSoft
    Row(
        modifier
            .heightIn(min = 38.dp)
            .then(
                if (onDark) Modifier.background(Color.White.copy(alpha = 0.15f), shape)
                else Modifier.liquidGlass(shape = shape, tone = GlassTone.Frost, elevation = 2.dp)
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
                color = if (onDark) Color.White else GlassColors.Blue,
            )
        } else {
            GlassIconView(GlassIcon.Refresh, Modifier.size(14.dp), tint = ink)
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
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    tone: GlassTone = GlassTone.Frost,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .fillMaxWidth()
            .liquidGlass(shape, tone, elevation = 5.dp)
            .then(if (onClick != null) Modifier.clickable(interactionSource = null, indication = null, onClick = onClick) else Modifier)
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

/** 方案 B 输入框：浅灰底 + 细描边，聚焦变蓝；label 为空时不占位。 */
@Composable
fun GlassTextField(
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
        focused -> GlassColors.Blue.copy(alpha = 0.55f)
        else -> GlassColors.Line
    }
    val fieldBg = when {
        !enabled -> GlassColors.Surface2
        focused -> GlassColors.Surface
        else -> GlassColors.Surface2
    }
    Column(modifier.fillMaxWidth()) {
        if (label.isNotBlank()) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (focused) GlassColors.BlueDeep else GlassColors.InkSoft,
            )
            Spacer(Modifier.height(6.dp))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .background(fieldBg, shape)
                .border(1.dp, borderColor, shape)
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
                    color = if (enabled) GlassColors.Ink else GlassColors.InkSoft,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                ),
                cursorBrush = SolidColor(GlassColors.Blue),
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
                                color = GlassColors.Placeholder,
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
fun GlassSwitch(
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
            .background(if (checked) GlassColors.Green else GlassColors.SwitchOff)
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
fun GlassCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = CircleShape
    Box(
        modifier
            .size(24.dp)
            .background(if (checked) GlassColors.Blue else GlassColors.Surface, shape)
            .border(1.5.dp, if (checked) GlassColors.Blue else GlassColors.LineStrong, shape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) GlassIconView(GlassIcon.Check, Modifier.size(14.dp), tint = Color.White)
    }
}

/* ───────────────────────── 选择行 / 底部面板 ───────────────────────── */

@Composable
fun GlassSelectRow(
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
                        .background(GlassColors.BlueSoft, shape)
                        .border(1.dp, GlassColors.Blue.copy(alpha = 0.4f), shape)
                } else {
                    Modifier
                        .liquidGlass(shape, GlassTone.Frost, elevation = 1.dp)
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
                color = if (selected) GlassColors.BlueDeep else GlassColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) GlassColors.BlueDeep.copy(alpha = 0.75f) else GlassColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            GlassIconView(GlassIcon.Check, Modifier.size(16.dp), tint = GlassColors.Blue)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionSheet(
    title: String,
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val visible = remember(options, query) {
        if (query.isBlank()) options else options.filter { it.contains(query, ignoreCase = true) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = GlassColors.Sheet,
        scrimColor = GlassColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(GlassColors.Handle))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = GlassColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                Text("${options.size} 项", style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
            }
            if (options.size > 10) {
                Spacer(Modifier.height(10.dp))
                GlassTextField(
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
                Modifier.fillMaxWidth().heightIn(max = 460.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible.size) { index ->
                    val option = visible[index]
                    GlassSelectRow(
                        label = option,
                        selected = option == selected,
                        onClick = { onSelect(option); onDismiss() },
                    )
                }
                if (visible.isEmpty()) {
                    item {
                        Text(
                            "没有匹配的选项",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkFaint,
                            modifier = Modifier.padding(vertical = 18.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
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
                GlassChip(
                    label = option,
                    selected = option == selected,
                    role = Role.RadioButton,
                    onClick = { onSelect(option) },
                )
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlassButton(onClick = { onMore() }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    selected ?: "选择…",
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                GlassChevron(Modifier.size(14.dp))
            }
        }
    }
}

/* ───────────────────────── 弹窗 ───────────────────────── */

@Composable
fun GlassDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
    danger: Boolean = false,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(24.dp), GlassTone.Frost, elevation = 18.dp)
                .padding(22.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(8.dp))
            Text(message, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = GlassColors.InkSoft)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                GlassButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(dismissLabel, color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
                }
                GlassButton(
                    onClick = onConfirm,
                    filled = true,
                    danger = danger,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        confirmLabel,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
fun GlassDialogSurface(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = true)) {
        Column(
            modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(24.dp), GlassTone.Frost, elevation = 18.dp)
                .padding(16.dp),
            content = content,
        )
    }
}

/* ───────────────────────── 批量选择操作栏按钮 ───────────────────────── */

/** 底部批量操作栏按钮（图库 / 提示词库共用同一套样式）。 */
@Composable
fun SelectAction(
    icon: GlassIcon,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    Column(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(13.dp))
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GlassIconView(
            icon,
            Modifier.size(19.dp),
            tint = (if (danger) GlassColors.Danger else GlassColors.Ink).copy(alpha = if (enabled) 1f else 0.35f),
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
            fontWeight = FontWeight.Medium,
            color = (if (danger) GlassColors.Danger else GlassColors.Ink).copy(alpha = if (enabled) 1f else 0.35f),
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 小文字 ───────────────────────── */

@Composable
fun GlassSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
        fontWeight = FontWeight.SemiBold,
        color = GlassColors.InkSoft,
        modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
fun GlassHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
        color = GlassColors.InkSoft,
        modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp),
    )
}
