package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/* ───────────────────────── 胶囊按钮 ───────────────────────── */

/**
 * 全局唯一的按钮：胶囊 + 玻璃材质 + 按压缩放/跟手高光。
 * filled = true 是主按钮（薄荷实心），否则是磨砂玻璃次按钮。
 */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
    danger: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 11.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val highlight = rememberInteractiveHighlight()
    val shape = RoundedCornerShape(50)
    val tone = when {
        danger -> GlassTone.Danger
        filled -> GlassTone.Mint
        else -> GlassTone.Frost
    }
    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .liquidGlass(shape = shape, tone = tone, elevation = if (filled) 8.dp else 4.dp)
            .graphicsLayer {
                val scale = lerp(1f, 0.96f, highlight.pressProgress)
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
            .alpha(if (enabled) 1f else 0.45f)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content,
    )
}

/** 纯图标按钮（圆形玻璃）：返回、关闭等。 */
@Composable
fun GlassIconButton(
    icon: GlassIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = GlassColors.Ink,
    size: Dp = 40.dp,
    contentDescription: String? = null,
) {
    val highlight = rememberInteractiveHighlight()
    Box(
        modifier
            .size(size)
            .liquidGlass(CircleShape, GlassTone.Frost, elevation = 3.dp)
            .graphicsLayer {
                val scale = lerp(1f, 0.92f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            // 纯图标按钮没有文字，读屏只能靠这里补的 contentDescription
            .semantics { contentDescription?.let { this.contentDescription = it } }
            .then(highlight.modifier)
            .then(highlight.gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        GlassIconView(icon, Modifier.size(size * 0.46f), tint = tint)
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
    /** 有选中态的胶囊传 Role.RadioButton，用 selectable 暴露给读屏；纯动作胶囊留空。 */
    role: Role? = null,
    onClick: () -> Unit,
) {
    val highlight = rememberInteractiveHighlight()
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .heightIn(min = 36.dp)
            .liquidGlass(
                shape = shape,
                tone = if (selected) GlassTone.Mint else GlassTone.Frost,
                elevation = if (selected) 5.dp else 2.dp,
            )
            .graphicsLayer {
                val scale = lerp(1f, 0.95f, highlight.pressProgress)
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
            .alpha(if (enabled) 1f else 0.45f)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            GlassIconView(
                leadingIcon,
                Modifier.size(14.dp),
                tint = if (selected) Color.White else GlassColors.InkSoft,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color.White else GlassColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ───────────────────────── 分段（普通/专业） ───────────────────────── */

@Composable
fun GlassSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val shape = RoundedCornerShape(50)
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val pillProgress by animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 420f),
        label = "segment",
    )
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .height(38.dp)
            .liquidGlass(shape, GlassTone.Clear, elevation = 2.dp),
    ) {
        val padding = 3.dp
        val cell = (maxWidth - padding * 2) / options.size
        Box(
            Modifier
                .padding(horizontal = padding)
                .width(cell)
                .height(32.dp)
                .graphicsLayer {
                    translationX = cell.toPx() * pillProgress
                }
                .liquidGlass(RoundedCornerShape(50), GlassTone.Frost, elevation = 4.dp),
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
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) GlassColors.MintDeep else GlassColors.InkSoft,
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
    val highlight = rememberInteractiveHighlight()
    // onDark 用在薄荷大卡上：白色玻璃 + 深绿字，保证对比度（白字压白玻璃会看不清）
    val ink = if (onDark) GlassColors.MintDeep else GlassColors.InkSoft
    Row(
        modifier
            .heightIn(min = 34.dp)
            .liquidGlass(
                shape = shape,
                tone = if (onDark) GlassTone.Frost else GlassTone.Clear,
                elevation = 3.dp,
            )
            .graphicsLayer {
                val scale = lerp(1f, 0.94f, highlight.pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clickable(enabled = !loading, interactionSource = null, indication = null, onClick = onClick)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = GlassColors.MintDeep,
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

/** 全局统一的玻璃输入框（替代 Material OutlinedTextField）。 */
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
    /** 密码框传 PasswordVisualTransformation()；普通输入保持默认 */
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Column(modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (focused) GlassColors.MintDeep else GlassColors.InkSoft,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(16.dp),
                    tone = GlassTone.Clear,
                    elevation = if (focused) 6.dp else 2.dp,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                interactionSource = interaction,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = GlassColors.Ink),
                cursorBrush = SolidColor(GlassColors.MintDeep),
                keyboardOptions = keyboardOptions,
                visualTransformation = visualTransformation,
                singleLine = singleLine,
                minLines = if (singleLine) 1 else minLines,
                maxLines = if (singleLine) 1 else maxLines.coerceAtLeast(if (singleLine) 1 else minLines),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty() && placeholder != null) {
                            Text(
                                placeholder,
                                style = MaterialTheme.typography.bodyMedium,
                                color = GlassColors.InkFaint.copy(alpha = 0.75f),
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
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
        label = "switch",
    )
    Box(
        modifier
            .width(48.dp)
            .height(28.dp)
            .clip(CircleShape)
            .then(
                if (checked) {
                    Modifier.background(Brush.verticalGradient(listOf(Color(0xFF5AC7A7), Color(0xFF2F9578))))
                } else {
                    Modifier.background(Color(0x1F2E5A48))
                }
            )
            .then(Modifier.liquidGlass(CircleShape, if (checked) GlassTone.Mint else GlassTone.Clear, elevation = 2.dp))
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Switch,
            ) { onCheckedChange(!checked) }
            .padding(3.dp)
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                // spring 回弹的瞬间 offset 可能是负值，padding 不允许负数 → 夹住
                .padding(start = offset.coerceAtLeast(0.dp))
                .size(22.dp)
                .liquidGlass(CircleShape, GlassTone.Frost, elevation = 4.dp)
                .background(Color.White.copy(alpha = 0.92f), CircleShape),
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
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .size(24.dp)
            .liquidGlass(shape, if (checked) GlassTone.Mint else GlassTone.Clear, elevation = 1.dp)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Checkbox,
            ) { onCheckedChange(!checked) }
            .alpha(if (enabled) 1f else 0.4f),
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
                if (selected) Modifier.liquidGlass(shape, GlassTone.Mint, elevation = 3.dp)
                else Modifier.liquidGlass(shape, GlassTone.Clear, elevation = 1.dp)
            )
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) Color.White else GlassColors.Ink,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) Color.White.copy(alpha = 0.8f) else GlassColors.InkSoft,
                )
            }
        }
        if (selected) {
            GlassIconView(GlassIcon.Check, Modifier.size(16.dp), tint = Color.White)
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
        containerColor = Color(0xFFF3FAF6),
        scrimColor = Color(0x66001810),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                Box(Modifier.width(38.dp).height(4.dp).clip(RoundedCornerShape(50)).background(Color(0x33000000)))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = GlassColors.Ink, modifier = Modifier.weight(1f))
                Text("${options.size} 项", style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
            }
            if (options.size > 10) {
                Spacer(Modifier.height(10.dp))
                GlassTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索",
                    placeholder = "输入关键字…",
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

/** 危险操作/提示确认框（统一玻璃样式，替代 Material AlertDialog）。 */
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
                .liquidGlass(RoundedCornerShape(26.dp), GlassTone.Frost, elevation = 18.dp)
                .padding(22.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = GlassColors.Ink)
            Spacer(Modifier.height(8.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                GlassButton(onClick = onDismiss) {
                    Text(dismissLabel, color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
                }
                GlassButton(onClick = onConfirm, filled = true, danger = danger) {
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

/** 通用玻璃弹窗外壳（看图器等自定义内容用）。 */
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
                .liquidGlass(RoundedCornerShape(26.dp), GlassTone.Frost, elevation = 18.dp)
                .padding(14.dp),
            content = content,
        )
    }
}

/* ───────────────────────── 小文字 ───────────────────────── */

@Composable
fun GlassSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = GlassColors.InkSoft,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

@Composable
fun GlassHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = GlassColors.InkSoft,
        modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp),
    )
}
