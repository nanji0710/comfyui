package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val GlassFill = Color(0xF2E9F5EF)
private val GlassFillLight = Color(0xF7FFFFFF)
private val GlassStroke = Color(0x33407A62)
private val Capsule = RoundedCornerShape(50)

/** 胶囊按钮：玻璃底 + 轻微按压缩放，对齐 参考项目 的 LiquidGlassButton。 */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.96f else 1f, label = "glass-button")
    val fill = if (filled) Brush.horizontalGradient(listOf(Color(0xFF58C3A2), Color(0xFF3FA98A)))
    else Brush.verticalGradient(listOf(GlassFillLight, GlassFill))
    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(Capsule)
            .background(fill)
            .border(1.dp, if (filled) Color.Transparent else GlassStroke, Capsule)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
            ) { onClick() }
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content,
    )
}

/** 胶囊选择块（对应 参考项目 的 LiquidFilterChip）：选中=主色淡底+主色字。 */
@Composable
fun GlassChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, label = "glass-chip")
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(Capsule)
            .background(if (selected) Color(0xFFD7EFE6) else Color(0xB3FFFFFF))
            .border(1.dp, if (selected) AccentSoft.copy(alpha = 0.55f) else GlassStroke, Capsule)
            .clickable(interactionSource = interaction, indication = null) { onClick() }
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

/** 可选中的卡片行：用于“选择”类弹层与列表。 */
@Composable
fun GlassSelectRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Color(0xFFD7EFE6) else Color(0x80FFFFFF))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = if (selected) AccentLight else MaterialTheme.colorScheme.onSurface)
            if (supporting != null) {
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
        if (selected) {
            Text("✓", color = AccentLight, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** 底部选择面板：选项多时用它，替代下拉菜单（手机上更好点）。列表可滚动，几十个选项也不撑破。 */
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
        containerColor = Color(0xFFFFFFFF),
        scrimColor = Color(0x99000000),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 6.dp)) {
                Box(Modifier.width(36.dp).height(4.dp).clip(Capsule).background(Color(0x33000000)))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 20.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = TextMuted, modifier = Modifier.weight(1f))
                Text("${options.size} 项", style = MaterialTheme.typography.labelSmall, color = TextMuted)
            }
            if (options.size > 10) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索选项…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 460.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                items(visible.size) { index ->
                    val option = visible[index]
                    GlassSelectRow(
                        label = option,
                        selected = option == selected,
                        onClick = { onSelect(option); onDismiss() },
                    )
                    Spacer(Modifier.height(4.dp))
                }
                if (visible.isEmpty()) {
                    item {
                        Text(
                            "没有匹配的选项",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }
}

/** 胶囊底栏：真有 backdrop 时走液态玻璃（模糊+折射），没有则退化为半透明实色。 */
@Composable
fun GlassBottomBar(
    items: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backdrop = LocalPageBackdrop.current
    val shell = if (backdrop != null) {
        Modifier
            .liquidGlass(
                backdrop,
                shape = Capsule,
                surface = Color(0x0EFFFFFF),
                blurRadius = 20.dp,
                lensRadius = 34.dp,
            )
            .border(1.dp, Color(0x59FFFFFF), Capsule)
    } else {
        Modifier.border(1.dp, Color(0x59FFFFFF), Capsule)
    }
    Box(modifier.fillMaxWidth().then(shell)) {
        // 兜底玻璃底：一条和页面同色系的极光渐变。拿不到实时模糊的设备上也还是彩色玻璃，
        // 拿得到模糊时它会和采样结果叠在一起，颜色更「厚」。
        Box(
            Modifier
                .matchParentSize()
                .drawBehind {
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
                    drawRect(
                        Brush.verticalGradient(
                            listOf(Color(0x38FFFFFF), Color(0x00FFFFFF), Color(0x1AFFFFFF)),
                        )
                    )
                },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
        items.forEachIndexed { index, (icon, label) ->
            val selected = index == selectedIndex
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(Capsule)
                    .background(
                        if (selected) Brush.verticalGradient(listOf(Color(0xFF4FB492), Color(0xFF3FA98A)))
                        else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    icon,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) Color.White else TextMuted,
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) Color.White else TextMuted,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
        }
    }
}

/** 刷新胶囊：加载时原地转圈，避免“点了没反应”的错觉。 */
@Composable
fun RefreshChip(loading: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = Capsule
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xB3FFFFFF))
            .border(1.dp, GlassStroke, shape)
            .clickable(enabled = !loading, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = AccentLight,
            )
        } else {
            Text("刷新", style = MaterialTheme.typography.bodySmall, color = TextMuted, maxLines = 1)
        }
    }
}

/** 分段控件（普通 / 专业）：胶囊外壳 + 选中半块薄荷色。 */
@Composable
fun GlassSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(Capsule)
            .background(Color(0x8CF2F8F4))
            .border(1.dp, GlassStroke, Capsule)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(Capsule)
                    .background(if (selected) Color(0xFFD9F0E7) else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 7.dp),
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
                GlassChip(option, option == selected, onClick = { onSelect(option) })
            }
        }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            GlassButton(onClick = { onMore() }, modifier = Modifier.weight(1f)) {
                Text(selected ?: "选择…", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
    }
}
