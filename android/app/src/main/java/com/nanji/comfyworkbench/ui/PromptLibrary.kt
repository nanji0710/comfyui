package com.nanji.comfyworkbench.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.PromptCategories
import com.nanji.comfyworkbench.data.PromptItem
import com.nanji.comfyworkbench.data.PromptThemes
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import kotlinx.coroutines.launch

/**
 * 提示词库（正向 / 反向）。
 *
 * 数据规则（和服务端契约一致）：
 *  - 所有登录账号都能看到自己建的 + 管理员 shared 共享的；
 *  - 管理员能改 / 删全部，也能把某条设成 shared；
 *  - 普通账号只能改 / 删自己建的 —— 共享条目必然是管理员设的，所以在客户端按
 *    「shared 的不能改」判断就够了，不用额外拿账号 id。
 *  - 正向提示词只保存自动拆分的分类片段，不再保存完整原文；反向提示词不分类。
 */

private fun matchesPromptCategory(item: PromptItem, category: String): Boolean = when (category) {
    "", "all" -> true
    else -> !item.isNegative && item.category == category
}

private val promptCategoryOptions: List<Pair<String, String>> =
    listOf("all" to "全部") + PromptCategories.positive

/* ───────────────────────── 模板表单：输入框 + 词库入口 ───────────────────────── */

/** 模板表单里每个提示词输入框：字段标题行 + 紫色「从词库选择」小按钮 + 文本域 + 字数。 */
@Composable
fun PromptInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    minLines: Int,
    maxLines: Int,
    onOpenPicker: () -> Unit,
    onDraw: (() -> Unit)? = null,
    drawing: Boolean = false,
    themeLabel: String? = null,
    onThemeClick: (() -> Unit)? = null,
    onSavePack: (() -> Unit)? = null,
    onExpand: (() -> Unit)? = null,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.InkSoft,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onExpand != null) {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onExpand)
                            .semantics { contentDescription = "展开编辑提示词" },
                        contentAlignment = Alignment.Center,
                    ) {
                        WbIconView(WbIcon.Edit, Modifier.size(18.dp), tint = WbColors.InkSoft)
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(50))
                    .background(WbColors.BlueSoft)
                    .clickable(interactionSource = null, indication = null, onClick = onOpenPicker)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WbIconView(WbIcon.Book, Modifier.size(13.dp), tint = WbColors.BlueDeep)
                Text(
                    "从词库选择",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.BlueDeep,
                    maxLines = 1,
                )
            }
            if (onDraw != null) {
                Spacer(Modifier.width(6.dp))
                Row(
                    Modifier
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(50))
                        .background(WbColors.BlueSoft.copy(alpha = 0.62f))
                        .clickable(enabled = !drawing, interactionSource = null, indication = null, onClick = onDraw)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (drawing) {
                        CircularProgressIndicator(
                            Modifier.size(12.dp),
                            strokeWidth = 1.8.dp,
                            color = WbColors.BlueDeep,
                        )
                    } else {
                        WbIconView(WbIcon.Dice, Modifier.size(13.dp), tint = WbColors.BlueDeep)
                    }
                    Text(
                        if (drawing) "抽卡中" else "抽卡",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.BlueDeep,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        WbTextField(
            value = value,
            onValueChange = onValueChange,
            label = "",
            placeholder = placeholder,
            minLines = minLines,
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onThemeClick != null || onSavePack != null) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onThemeClick != null) {
                        Row(
                            Modifier
                                .weight(1f, fill = false)
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(50))
                                .background(WbColors.BlueSoft)
                                .clickable(interactionSource = null, indication = null, onClick = onThemeClick)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                "主题：${themeLabel?.takeIf { it.isNotBlank() } ?: "随机主题"}",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.Bold,
                                color = WbColors.BlueDeep,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            WbIconView(WbIcon.ChevronDown, Modifier.size(11.dp), tint = WbColors.BlueDeep)
                        }
                    }
                    if (onSavePack != null) {
                        Row(
                            Modifier
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable(interactionSource = null, indication = null, onClick = onSavePack)
                                .padding(horizontal = 7.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            WbIconView(WbIcon.Plus, Modifier.size(11.dp), tint = WbColors.BlueInk)
                            Text(
                                "存为搭配",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.Bold,
                                color = WbColors.BlueInk,
                                maxLines = 1,
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.width(4.dp))
            Text(
                "${value.length} / 2000",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkFaint,
                modifier = Modifier.padding(end = 2.dp),
            )
        }
    }
}

@Composable
private fun PromptThemePills(themes: List<String>, themed: Boolean, max: Int = 3) {
    if (themes.isEmpty() && themed) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (themes.isEmpty()) {
            IosPill("分类中", WbColors.InkSoft, WbColors.Fill)
        } else {
            themes.take(max).forEach { theme ->
                IosPill(theme, WbColors.BlueDeep, WbColors.BlueSoft)
            }
            if (themes.size > max) {
                Text(
                    "+${themes.size - max}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkFaint,
                )
            }
        }
    }
}

/* ───────────────────────── 选择面板（底部弹层） ───────────────────────── */

/**
 * 「从提示词库选择」面板：按当前字段自动选中正向 / 反向，可搜索；
 * 点一条后若输入框已有内容，可选择「替换」或「追加」；也能把当前输入框内容存进词库。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptPickerSheet(
    api: WorkbenchApi,
    kind: String,
    fieldLabel: String,
    currentText: String,
    templateName: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var library by remember { mutableStateOf(WorkbenchStore.prompts ?: emptyList()) }
    var loading by remember { mutableStateOf(library.isEmpty()) }
    var filter by remember { mutableStateOf(if (kind == "negative") "negative" else "positive") }
    var categoryFilter by remember { mutableStateOf("all") }
    var themeFilter by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var picked by remember { mutableStateOf<PromptItem?>(null) }

    LaunchedEffect(reload) {
        loading = true
        error = null
        val ticket = WorkbenchStore.beginLoad("prompts", "prompts")
        runCatching { api.prompts() }
            .onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) {
                    library = it
                    WorkbenchStore.savePrompts(it)
                    error = null
                }
            }
            .onFailure { if (library.isEmpty()) error = "读取词库失败：${it.message ?: "网络错误"}" }
        loading = false
    }

    val keyword = query.trim()
    val visible = remember(library, filter, categoryFilter, themeFilter, keyword) {
        library.filter { item ->
            val kindOk = if (filter == "negative") {
                item.isNegative && !item.disabled
            } else {
                !item.isNegative && !item.disabled && !PromptCategories.isHidden(item.category) &&
                    matchesPromptCategory(item, categoryFilter)
            }
            val themeOk = themeFilter == "all" || item.themes.contains(themeFilter)
            kindOk && themeOk && (keyword.isBlank() || listOf(item.text, item.label, item.template)
                .any { it.contains(keyword, ignoreCase = true) } ||
                item.themes.any { it.contains(keyword, ignoreCase = true) })
        }
    }

    fun saveCurrent() {
        val body = currentText.trim()
        if (body.isBlank() || saving) return
        saving = true
        savedHint = null
        error = null
        scope.launch {
            runCatching {
                api.createPrompt(
                    text = body,
                    label = body.replace("\n", " ").take(12),
                    kind = if (kind == "negative") "negative" else "positive",
                    template = templateName.takeIf { it.isNotBlank() },
                    shared = null,
                )
            }.onSuccess { result ->
                savedHint = when {
                    result.saved > 0 && result.skipped > 0 -> "已存${result.saved}条，跳过重复"
                    result.saved > 0 -> "已存进词库"
                    result.duplicate || result.skipped > 0 -> "已存在，已跳过"
                    else -> "未新增提示词"
                }
                reload += 1
            }.onFailure { error = "存进词库失败：${it.message ?: "网络错误"}" }
            saving = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = WbColors.Sheet,
        scrimColor = WbColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(WbColors.Handle))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "从提示词库选择",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = WbColors.Ink,
                    )
                    Text(
                        "填入：$fieldLabel",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text("${visible.size} 条", style = MaterialTheme.typography.labelSmall, color = WbColors.InkFaint)
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(horizontal = 16.dp)) {
                WbSegmented(
                    options = listOf("正向", "反向"),
                    selectedIndex = if (filter == "negative") 1 else 0,
                    onSelect = {
                        filter = if (it == 1) "negative" else "positive"
                        picked = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (filter != "negative") {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    promptCategoryOptions.forEach { (key, label) ->
                        ChoicePill(
                            label = label,
                            selected = categoryFilter == key,
                            onClick = {
                                categoryFilter = key
                                picked = null
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ChoicePill(
                    label = "全部主题",
                    selected = themeFilter == "all",
                    onClick = {
                        themeFilter = "all"
                        picked = null
                    },
                )
                PromptThemes.labels.forEach { theme ->
                    ChoicePill(
                        label = theme,
                        selected = themeFilter == theme,
                        onClick = {
                            themeFilter = theme
                            picked = null
                        },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            PromptSearchBox(
                value = query,
                onValueChange = { query = it; picked = null },
                placeholder = "搜名称 / 正文 / 来源工作流",
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                WbButton(
                    onClick = { saveCurrent() },
                    enabled = currentText.isNotBlank() && !saving,
                    filled = true,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        WbIconView(WbIcon.Plus, Modifier.size(14.dp), tint = Color.White)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (saving) "正在保存…" else "存进词库（${if (kind == "negative") "反向" else "正向"}）",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                savedHint?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = WbColors.Blue, fontWeight = FontWeight.SemiBold)
                }
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = WbColors.Danger,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            picked?.let { chosen ->
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .background(WbColors.BlueSoft, RoundedCornerShape(14.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        "已选：${chosen.title}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = WbColors.BlueDeep,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (currentText.isBlank()) {
                            WbButton(
                                onClick = { onPick(chosen.text) },
                                filled = true,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 10.dp),
                            ) {
                                Text("填入", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            WbButton(
                                onClick = { onPick(chosen.text) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 10.dp),
                            ) {
                                Text("替换", color = WbColors.Ink, fontWeight = FontWeight.SemiBold)
                            }
                            WbButton(
                                onClick = {
                                    val merged = currentText.trimEnd() + "\n" + chosen.text
                                    onPick(merged)
                                },
                                filled = true,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 10.dp),
                            ) {
                                Text("追加", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        MiniButton("取消", onClick = { picked = null })
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                    Spacer(Modifier.width(8.dp))
                    Text("正在读取词库…", style = MaterialTheme.typography.bodySmall, color = WbColors.InkSoft)
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 380.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { item ->
                    PromptPickRow(item, selected = picked?.id == item.id) {
                        if (currentText.isBlank()) onPick(item.text) else picked = item
                    }
                }
                if (!loading && visible.isEmpty()) {
                    item {
                        Text(
                            if (library.isEmpty()) "词库还是空的" else "没有匹配的提示词",
                            style = MaterialTheme.typography.bodySmall,
                            color = WbColors.InkFaint,
                            modifier = Modifier.padding(vertical = 18.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }
}

@Composable
private fun PromptPickRow(
    item: PromptItem,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(15.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.background(WbColors.BlueSoft, shape).border(1.dp, WbColors.Blue.copy(alpha = 0.4f), shape)
                } else {
                    Modifier.liquidGlass(shape, WbTone.Surface, elevation = 2.dp)
                }
            )
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!item.isNegative) {
                IosPill(item.categoryTitle.ifBlank { "正向片段" }, WbColors.BlueInk, WbColors.BlueSoft)
            }
            if (item.shared) {
                IosPill("共享", WbColors.WarnInk, WbColors.OrangeSoft)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            item.text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = WbColors.InkSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.themes.isNotEmpty() || !item.themed) {
            Spacer(Modifier.height(6.dp))
            PromptThemePills(item.themes, item.themed)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "来源：${item.template.ifBlank { "通用" }}",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = WbColors.InkFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ───────────────────────── 提示词库页面 ───────────────────────── */

@Composable
private fun PromptBarDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(22.dp)
            .background(WbColors.Line),
    )
}

/** 提示词库（二级页面）：所有账号都能进；管理员能管全部，普通账号只能改 / 删自己的。 */
@Composable
fun PromptLibraryScreen(api: WorkbenchApi, isAdmin: Boolean, onBack: () -> Unit = {}) {
    var library by remember { mutableStateOf(WorkbenchStore.prompts ?: emptyList()) }
    var loading by remember { mutableStateOf(library.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("all") }
    var categoryFilter by remember { mutableStateOf("all") }
    var themeFilter by remember { mutableStateOf("all") }
    var includeDisabled by remember { mutableStateOf(true) }
    var draftTheme by remember { mutableStateOf("all") }
    var draftCategory by remember { mutableStateOf("all") }
    var draftIncludeDisabled by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PromptItem?>(null) }
    var deleting by remember { mutableStateOf<PromptItem?>(null) }
    var importing by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var showFilter by remember { mutableStateOf(false) }
    var copySnackbar by remember { mutableStateOf<Pair<String, String>?>(null) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var bulkDeleting by remember { mutableStateOf(false) }
    var bulkBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = WorkbenchStore.promptScroll
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    LaunchedEffect(filter, categoryFilter, themeFilter, query) {
        selectedIds = emptySet()
        bulkDeleting = false
    }
    LaunchedEffect(library) {
        val known = library.map { it.id }.toSet()
        if (selectedIds.any { it !in known }) selectedIds = selectedIds.filter { it in known }.toSet()
    }

    LaunchedEffect(reload) {
        loading = true
        error = null
        val ticket = WorkbenchStore.beginLoad("prompts", "prompts")
        runCatching { api.prompts() }
            .onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) {
                    library = it
                    WorkbenchStore.savePrompts(it)
                    error = null
                }
            }
            .onFailure { if (WorkbenchStore.acceptLoad(ticket)) error = "读取词库失败：${it.message ?: "网络错误"}" }
        loading = false
    }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                reload += 1
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "操作失败"
            }
        }
    }

    val keyword = query.trim()
    val filtered = remember(library, filter, categoryFilter, themeFilter, keyword, includeDisabled) {
        library.filter { item ->
            if (!includeDisabled && item.disabled) return@filter false
            val categoryOk = when (filter) {
                "negative" -> item.isNegative
                "positive" -> !item.isNegative && !PromptCategories.isHidden(item.category) &&
                    matchesPromptCategory(item, categoryFilter)
                else -> when {
                    item.isNegative -> categoryFilter == "all"
                    else -> !PromptCategories.isHidden(item.category) &&
                        matchesPromptCategory(item, categoryFilter)
                }
            }
            val themeOk = themeFilter == "all" || item.themes.contains(themeFilter)
            categoryOk && themeOk && (keyword.isBlank() || listOf(item.text, item.label, item.template)
                .any { it.contains(keyword, ignoreCase = true) } ||
                item.themes.any { it.contains(keyword, ignoreCase = true) })
        }
    }
    val positives = filtered.filter { !it.isNegative }
    val negatives = filtered.filter { it.isNegative }
    val partsByCategory = PromptCategories.positive.mapNotNull { (key, label) ->
        val items = positives.filter { it.category == key }
        if (items.isEmpty()) null else Triple(key, label, items)
    }
    val categorizedIds = partsByCategory.flatMap { it.third }.map { it.id }.toSet()
    val uncategorizedPositives = positives.filter { it.id !in categorizedIds }
    val canManage: (PromptItem) -> Boolean = { item -> item.canManage ?: (isAdmin || !item.shared) }
    val activeFilterCount = (if (themeFilter != "all") 1 else 0) +
        (if (categoryFilter != "all") 1 else 0) +
        (if (!includeDisabled) 1 else 0)
    val batchSelectable = filtered.filter { canManage(it) }
    val batchAllSelected = batchSelectable.isNotEmpty() && batchSelectable.all { it.id in selectedIds }

    fun exitSelecting() {
        selecting = false
        selectedIds = emptySet()
        bulkDeleting = false
    }

    fun doBulk(action: String) {
        val targetIds = filtered.filter { it.id in selectedIds && canManage(it) }.map { it.id }
        if (targetIds.isEmpty() || bulkBusy) return
        bulkBusy = true
        scope.launch {
            try {
                val changed = api.bulkPrompts(action, targetIds)
                val actionLabel = when (action) {
                    "share" -> "已开启共享"
                    "unshare" -> "已取消共享"
                    "disable" -> "已禁用"
                    "enable" -> "已启用"
                    "delete" -> "已删除"
                    else -> "已处理"
                }
                val skipped = targetIds.size - changed
                val suffix = if (skipped > 0) "，跳过 $skipped 条无权/不存在" else ""
                Toast.makeText(context, "$actionLabel $changed 条$suffix", Toast.LENGTH_SHORT).show()
                bulkDeleting = false
                exitSelecting()
                reload += 1
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "批量操作失败"
                bulkDeleting = false
            } finally {
                bulkBusy = false
            }
        }
    }

    fun copyPrompt(text: String) {
        val previous = clipboard.getText()?.text.orEmpty()
        clipboard.setText(AnnotatedString(text))
        copySnackbar = "已复制提示词" to previous
    }

    LaunchedEffect(copySnackbar) {
        if (copySnackbar != null) {
            kotlinx.coroutines.delay(4000)
            copySnackbar = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        IosNavBar(
            title = if (selecting) "已选 ${selectedIds.size} 项" else "提示词库",
            backLabel = "返回",
            onBack = { if (selecting) exitSelecting() else onBack() },
            trailing = {
                if (!selecting) {
                    NavTextButton(text = "导入", onClick = { importing = true })
                    NavTextButton(
                        text = "全部复制",
                        enabled = filtered.isNotEmpty(),
                        onClick = {
                            copyPrompt(filtered.joinToString("\n") { it.text })
                        },
                    )
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().then(
                    if (selecting) Modifier else Modifier.navigationBarsPadding()
                ),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (selecting) 100.dp else 28.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
            item(key = "prompt-hero") {
                PromptHero(
                    positives = library.count { !it.isNegative && !it.disabled && !PromptCategories.isHidden(it.category) },
                    negatives = library.count { it.isNegative && !it.disabled },
                    onNew = { creating = true },
                    onBulk = {
                        selecting = true
                        selectedIds = emptySet()
                    },
                )
            }
            item(key = "prompt-controls") {
                Column {
                    WbSegmented(
                        options = listOf("全部", "正向", "反向"),
                        selectedIndex = when (filter) {
                            "positive" -> 1
                            "negative" -> 2
                            else -> 0
                        },
                        onSelect = {
                            filter = when (it) {
                                1 -> "positive"
                                2 -> "negative"
                                else -> "all"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (filter != "negative") {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            promptCategoryOptions.forEach { (key, label) ->
                                ChoicePill(
                                    label = label,
                                    selected = categoryFilter == key,
                                    onClick = { categoryFilter = key },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(9.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PromptSearchBox(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = "搜索名称、正文或主题",
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(if (activeFilterCount > 0) WbColors.BlueSoft else WbColors.FillStrong)
                                .border(
                                    1.dp,
                                    if (activeFilterCount > 0) WbColors.Blue.copy(alpha = 0.4f) else WbColors.Line.copy(alpha = 0.45f),
                                    RoundedCornerShape(13.dp),
                                )
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    draftTheme = themeFilter
                                    draftCategory = categoryFilter
                                    draftIncludeDisabled = includeDisabled
                                    showFilter = true
                                }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            WbIconView(
                                WbIcon.Gear,
                                Modifier.size(15.dp),
                                tint = if (activeFilterCount > 0) WbColors.BlueInk else WbColors.InkSoft,
                            )
                            Text(
                                "筛选",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                fontWeight = FontWeight.Bold,
                                color = if (activeFilterCount > 0) WbColors.BlueInk else WbColors.InkSoft,
                            )
                            if (activeFilterCount > 0) {
                                Box(
                                    Modifier
                                        .size(17.dp)
                                        .background(WbColors.Blue, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "$activeFilterCount",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                    }
                    if (activeFilterCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (themeFilter != "all") {
                                ActiveFilterChip("主题 · $themeFilter") { themeFilter = "all" }
                            }
                            if (categoryFilter != "all") {
                                ActiveFilterChip("分类 · ${promptCategoryOptions.firstOrNull { it.first == categoryFilter }?.second ?: categoryFilter}") {
                                    categoryFilter = "all"
                                }
                            }
                            if (!includeDisabled) {
                                ActiveFilterChip("隐藏已禁用") { includeDisabled = true }
                            }
                            Text(
                                "重置",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.Bold,
                                color = WbColors.BlueDeep,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                        categoryFilter = "all"
                                        themeFilter = "all"
                                        includeDisabled = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "共 ${filtered.size} 条" + if (filter == "negative") "反向提示词" else "正向片段",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkSoft,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "按分类与时间",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkFaint,
                        )
                    }
                }
            }
            if (selecting) {
                item(key = "prompt-batch-head") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WbColors.BlueSoft)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "已选 ${selectedIds.size} 条 · 共 ${filtered.size} 条",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = WbColors.BlueInk,
                            modifier = Modifier.weight(1f),
                        )
                        ChoicePill(
                            label = if (batchAllSelected) "取消全选" else "全选",
                            selected = batchAllSelected,
                            onClick = {
                                selectedIds = if (batchAllSelected) emptySet() else batchSelectable.map { it.id }.toSet()
                            },
                        )
                        ChoicePill(
                            label = "退出",
                            selected = false,
                            onClick = { exitSelecting() },
                        )
                    }
                }
            }
            if (loading && library.isEmpty()) {
                items(3, key = { "prompt-loading-$it" }) {
                    WbSkeletonCard(height = 132.dp)
                }
            }
            error?.let { message ->
                item(key = "prompt-error") {
                    WbCard(Modifier.fillMaxWidth(), onClick = { reload += 1 }) {
                        Text(message, style = MaterialTheme.typography.bodySmall, color = WbColors.Danger)
                        Text("点一下重试", style = MaterialTheme.typography.labelSmall, color = WbColors.InkFaint)
                    }
                }
            }
            if (!loading && filtered.isEmpty() && error == null) {
                item(key = "prompt-empty") {
                    EmptyState(
                        icon = WbIcon.Book,
                        title = if (library.isEmpty()) "词库还是空的" else "没有匹配的提示词",
                        tint = WbColors.Blue,
                        background = WbColors.BlueSoft,
                    )
                }
            }
            if (filter != "negative") {
                partsByCategory.forEach { (key, label, items) ->
                    item(key = "group-part-$key") {
                        PromptGroupTitle("$label · ${items.size}")
                    }
                    items(items, key = { "part-${it.id}" }) { item ->
                        PromptCard(
                            item = item,
                            canManage = canManage(item),
                            selectable = selecting,
                            selected = item.id in selectedIds,
                            onToggleSelect = {
                                selectedIds = if (item.id in selectedIds) selectedIds - item.id else selectedIds + item.id
                            },
                            onCopy = { copyPrompt(item.text) },
                            onEdit = { editing = item },
                            onDelete = { deleting = item },
                            onStartSelect = {
                                selecting = true
                                selectedIds = setOf(item.id)
                            },
                        )
                    }
                }
                if (uncategorizedPositives.isNotEmpty()) {
                    item(key = "group-positive-uncategorized") {
                        PromptGroupTitle("正向提示词 · ${uncategorizedPositives.size}")
                    }
                    items(uncategorizedPositives, key = { "uncat-${it.id}" }) { item ->
                        PromptCard(
                            item = item,
                            canManage = canManage(item),
                            selectable = selecting,
                            selected = item.id in selectedIds,
                            onToggleSelect = {
                                selectedIds = if (item.id in selectedIds) selectedIds - item.id else selectedIds + item.id
                            },
                            onCopy = { copyPrompt(item.text) },
                            onEdit = { editing = item },
                            onDelete = { deleting = item },
                            onStartSelect = {
                                selecting = true
                                selectedIds = setOf(item.id)
                            },
                        )
                    }
                }
            }
            if (negatives.isNotEmpty() && (filter == "negative" || categoryFilter == "all")) {
                item(key = "group-negative") {
                    PromptGroupTitle("反向提示词 · ${negatives.size}")
                }
                items(negatives, key = { "n-${it.id}" }) { item ->
                    PromptCard(
                        item = item,
                        canManage = canManage(item),
                        selectable = selecting,
                        selected = item.id in selectedIds,
                        onToggleSelect = {
                            selectedIds = if (item.id in selectedIds) selectedIds - item.id else selectedIds + item.id
                        },
                        onCopy = { copyPrompt(item.text) },
                        onEdit = { editing = item },
                        onDelete = { deleting = item },
                        onStartSelect = {
                            selecting = true
                            selectedIds = setOf(item.id)
                        },
                    )
                }
            }
        }
        if (!selecting) {
            copySnackbar?.let { (message, previous) ->
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    WbSnackbar(
                        message = message,
                        actionLabel = "撤销",
                        onAction = {
                            clipboard.setText(AnnotatedString(previous))
                            copySnackbar = null
                        },
                    )
                }
            }
        }
        if (selecting) {
            val selectable = filtered.filter { canManage(it) }
            val allSelected = selectable.isNotEmpty() && selectable.all { it.id in selectedIds }
            val chosen = library.filter { it.id in selectedIds && canManage(it) }
            val allDisabled = chosen.isNotEmpty() && chosen.all { it.disabled }
            val allShared = chosen.isNotEmpty() && chosen.all { it.shared }
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .wbLiquidGlass(RoundedCornerShape(34.dp), elevation = 18.dp, strong = true)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectAction(
                    icon = WbIcon.Check,
                    label = if (allSelected) "全不选" else "全选",
                    modifier = Modifier.weight(1f),
                    enabled = selectable.isNotEmpty() && !bulkBusy,
                    onClick = {
                        selectedIds = if (allSelected) emptySet() else selectable.map { it.id }.toSet()
                    },
                )
                PromptBarDivider()
                SelectAction(
                    icon = if (allDisabled) WbIcon.Check else WbIcon.Lock,
                    label = if (allDisabled) "启用" else "禁用",
                    modifier = Modifier.weight(1f),
                    enabled = chosen.isNotEmpty() && !bulkBusy,
                    onClick = { doBulk(if (allDisabled) "enable" else "disable") },
                )
                if (isAdmin) {
                    PromptBarDivider()
                    SelectAction(
                        icon = if (allShared) WbIcon.Close else WbIcon.Globe,
                        label = if (allShared) "不共享" else "共享",
                        modifier = Modifier.weight(1f),
                        enabled = chosen.isNotEmpty() && !bulkBusy,
                        onClick = { doBulk(if (allShared) "unshare" else "share") },
                    )
                }
                PromptBarDivider()
                SelectAction(
                    icon = WbIcon.Trash,
                    label = "删除",
                    modifier = Modifier.weight(1f),
                    danger = true,
                    enabled = chosen.isNotEmpty() && !bulkBusy,
                    onClick = { bulkDeleting = true },
                )
                PromptBarDivider()
                SelectAction(
                    icon = WbIcon.Close,
                    label = "完成",
                    modifier = Modifier.weight(1f),
                    onClick = { exitSelecting() },
                )
            }
        }
        }
    }

    if (creating || editing != null) {
        val target = editing
        PromptEditDialog(
            initial = target,
            startKind = when {
                target != null -> if (target.isNegative) "negative" else "positive"
                filter == "negative" -> "negative"
                else -> "positive"
            },
            isAdmin = isAdmin,
            onDismiss = { creating = false; editing = null },
            onSave = { text, label, kind, shared, category ->
                if (target == null) {
                    val result = api.createPrompt(text = text, label = label, kind = kind, shared = shared)
                    if (result.saved <= 0) {
                        val msg = if (result.duplicate || result.skipped > 0) "提示词已存在，已跳过" else "未新增提示词"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    } else if (result.skipped > 0) {
                        Toast.makeText(context, "已存 ${result.saved} 条，跳过 ${result.skipped} 条重复", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    api.updatePrompt(
                        target.id,
                        text = text,
                        label = label,
                        kind = kind,
                        shared = shared,
                        category = category,
                    )
                }
                creating = false
                editing = null
                reload += 1
            },
        )
    }

    deleting?.let { item ->
        WbDialog(
            title = "删除这条提示词？",
            message = "删除后不可恢复。",
            confirmLabel = "删除",
            danger = true,
            onConfirm = {
                deleting = null
                act { api.deletePrompt(item.id) }
            },
            onDismiss = { deleting = null },
        )
    }

    if (bulkDeleting) {
        val chosenCount = filtered.count { it.id in selectedIds && canManage(it) }
        WbDialog(
            title = "删除选中的 $chosenCount 条提示词？",
            message = "删除后不可恢复。",
            confirmLabel = "删除",
            danger = true,
            onConfirm = { bulkDeleting = false; doBulk("delete") },
            onDismiss = { bulkDeleting = false },
        )
    }

    if (importing) {
        XhhImportSheet(
            api = api,
            isAdmin = isAdmin,
            onDismiss = { importing = false },
            onFill = null,
            onSaved = { reload += 1 },
        )
    }

    if (showFilter) {
        WbBottomSheet(onDismiss = { showFilter = false }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(
                    "筛选提示词",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.Ink,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "主题与显示状态",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 330.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WbSelectRow(
                        label = "全部主题",
                        selected = draftTheme == "all",
                        onClick = { draftTheme = "all" },
                    )
                    PromptThemes.labels.forEach { theme ->
                        WbSelectRow(
                            label = theme,
                            selected = draftTheme == theme,
                            onClick = { draftTheme = theme },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "分类",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.InkSoft,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    promptCategoryOptions.forEach { (key, label) ->
                        ChoicePill(
                            label = label,
                            selected = draftCategory == key,
                            onClick = { draftCategory = key },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "显示已禁用提示词",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = WbColors.Ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "关闭后，已禁用项不会出现在列表与抽卡里",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkSoft,
                        )
                    }
                    WbSwitch(
                        checked = draftIncludeDisabled,
                        onCheckedChange = { draftIncludeDisabled = it },
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WbButton(
                        onClick = {
                            draftTheme = "all"
                            draftCategory = "all"
                            draftIncludeDisabled = true
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("重置", color = WbColors.InkSoft, fontWeight = FontWeight.SemiBold)
                    }
                    WbButton(
                        onClick = {
                            themeFilter = draftTheme
                            categoryFilter = draftCategory
                            includeDisabled = draftIncludeDisabled
                            selectedIds = emptySet()
                            showFilter = false
                        },
                        filled = true,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("查看结果", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    BackHandler(enabled = showFilter || creating || editing != null || deleting != null || bulkDeleting || selecting) {
        when {
            showFilter -> showFilter = false
            bulkDeleting -> bulkDeleting = false
            creating || editing != null || deleting != null -> {
                creating = false
                editing = null
                deleting = null
            }
            else -> exitSelecting()
        }
    }
}

@Composable
private fun ActiveFilterChip(label: String, onRemove: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(50))
            .background(WbColors.BlueSoft)
            .border(1.dp, WbColors.Blue.copy(alpha = 0.32f), RoundedCornerShape(50))
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = WbColors.BlueInk,
            maxLines = 1,
        )
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(WbIcon.Close, Modifier.size(11.dp), tint = WbColors.BlueInk)
        }
    }
}

@Composable
private fun PromptHero(
    positives: Int,
    negatives: Int,
    onNew: () -> Unit,
    onBulk: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                // V3 暗房：提示词概览不再使用高饱和紫渐变，和首页主视觉一致走近黑蓝底。
                Brush.linearGradient(
                    listOf(Color(0xFF102033), Color(0xFF0B0D12), Color(0xFF08090C)),
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(24.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(47.dp)
                .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(WbIcon.Book, Modifier.size(24.dp), tint = WbColors.Blue)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "提示词概览",
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "$positives 条正向分类片段 · $negatives 条反向提示词",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        onBulk?.let { onBulkClick ->
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.16f))
                    .clickable(interactionSource = null, indication = null, onClick = onBulkClick)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WbIconView(WbIcon.Check, Modifier.size(13.dp), tint = Color.White)
                Text(
                    "批量",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            Spacer(Modifier.width(6.dp))
        }
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(WbColors.Surface)
                .clickable(interactionSource = null, indication = null, onClick = onNew)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            WbIconView(WbIcon.Plus, Modifier.size(13.dp), tint = WbColors.BlueDeep)
            Text(
                "新建",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.BlueDeep,
            )
        }
    }
}

@Composable
private fun PromptSearchBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(13.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .background(WbColors.FillStrong, shape)
            .border(1.dp, WbColors.Line.copy(alpha = 0.45f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WbIconView(WbIcon.Search, Modifier.size(17.dp), tint = WbColors.InkFaint)
        Box(Modifier.weight(1f).containVerticalScroll()) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = WbColors.InkFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, color = WbColors.Ink),
                cursorBrush = SolidColor(WbColors.Blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button) { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.Close, Modifier.size(17.dp), tint = WbColors.InkSoft)
            }
        }
    }
}

@Composable
private fun PromptGroupTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp, letterSpacing = 0.3.sp),
        fontWeight = FontWeight.Bold,
        color = WbColors.InkSoft,
        modifier = Modifier.padding(start = 3.dp, top = 8.dp, bottom = 1.dp),
    )
}

@Composable
private fun PromptCard(
    item: PromptItem,
    canManage: Boolean,
    selectable: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onStartSelect: () -> Unit = {},
) {
    WbCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = if (selectable && canManage) onToggleSelect else null,
        onLongClick = if (!selectable && canManage) onStartSelect else null,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selectable) {
                WbCheckbox(
                    checked = selected,
                    onCheckedChange = { if (canManage) onToggleSelect() },
                    enabled = canManage,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            Text(
                item.title,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp),
                fontWeight = FontWeight.Bold,
                color = if (item.disabled) WbColors.InkFaint else WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item.isNegative) {
                    IosPill("反向", WbColors.BlueDeep, WbColors.BlueSoft)
                } else {
                    IosPill(
                        item.categoryTitle.ifBlank { "正向片段" },
                        WbColors.BlueInk,
                        WbColors.BlueSoft,
                    )
                }
                if (item.shared) {
                    IosPill("共享", WbColors.WarnInk, WbColors.OrangeSoft)
                }
                if (item.disabled) {
                    IosPill("已禁用", WbColors.InkFaint, WbColors.FillStrong)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            item.text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
            color = WbColors.InkSoft,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.themes.isNotEmpty() || !item.themed) {
            Spacer(Modifier.height(7.dp))
            PromptThemePills(item.themes, item.themed)
        }
        Spacer(Modifier.height(9.dp))
        Text(
            buildString {
                append("来源：").append(item.template.ifBlank { "通用" })
                if (item.updatedAt > 0) append(" · 更新于 ").append(formatTime(item.updatedAt))
            },
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = WbColors.InkFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (canManage) {
                IosPill(
                    if (item.shared) "可共享" else "仅自己可见",
                    if (item.shared) WbColors.WarnInk else WbColors.InkSoft,
                    if (item.shared) WbColors.OrangeSoft else WbColors.Fill,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    WbIconView(WbIcon.Lock, Modifier.size(12.dp), tint = WbColors.InkFaint)
                    Text(
                        "共享只读",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (canManage) {
                    MiniButton("编辑", onClick = onEdit)
                    MiniButton("删除", onClick = onDelete, color = WbColors.DangerInk, background = WbColors.RedSoft)
                }
                MiniButton("复制", onClick = onCopy, color = WbColors.BlueDeep, background = WbColors.BlueSoft)
            }
        }
    }
}

/* ───────────────────────── 新建 / 编辑弹窗 ───────────────────────── */

@Composable
private fun PromptEditDialog(
    initial: PromptItem?,
    startKind: String,
    isAdmin: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (text: String, label: String, kind: String, shared: Boolean?, category: String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var text by remember(initial?.id) { mutableStateOf(initial?.text.orEmpty()) }
    var label by remember(initial?.id) { mutableStateOf(initial?.label.orEmpty()) }
    var kind by remember(initial?.id) {
        mutableStateOf(
            when {
                initial != null -> if (initial.isNegative) "negative" else "positive"
                startKind == "negative" -> "negative"
                else -> "positive"
            }
        )
    }
    var shared by remember(initial?.id) { mutableStateOf(initial?.shared == true) }
    var category by remember(initial?.id) { mutableStateOf(initial?.category.orEmpty()) }
    var localError by remember { mutableStateOf<String?>(null) }
    val isPositivePrompt = initial != null && !initial.isNegative

    WbBottomSheet(onDismiss = onDismiss) {
      Column(
          Modifier
              .fillMaxWidth()
              .imePadding()
              .heightIn(max = 540.dp)
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 20.dp),
      ) {
        Text(
            if (initial == null) "新建提示词" else "编辑提示词",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        WbTextField(
            value = text,
            onValueChange = { text = it; localError = null },
            label = "正文",
            placeholder = "描述你想要的画面…",
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        WbTextField(
            value = label,
            onValueChange = { label = it },
            label = "名称（可选）",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        if (!isPositivePrompt) {
            Spacer(Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp),
            ) {
                Text("类型", style = MaterialTheme.typography.labelMedium, color = WbColors.InkSoft)
                Spacer(Modifier.width(12.dp))
                ChoicePill(
                    label = "正向",
                    selected = kind == "positive",
                    onClick = { kind = "positive" },
                )
                Spacer(Modifier.width(8.dp))
                ChoicePill(
                    label = "反向",
                    selected = kind == "negative",
                    onClick = { kind = "negative" },
                )
            }
        }
        if (isPositivePrompt) {
            Spacer(Modifier.height(10.dp))
            Text(
                "分类（可手动纠正）",
                style = MaterialTheme.typography.labelMedium,
                color = WbColors.InkSoft,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PromptCategories.positive.forEach { (key, title) ->
                    ChoicePill(
                        label = title,
                        selected = category == key,
                        onClick = { category = key },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "正向提示词按分类片段保存，修改正文后会重新自动分类（手动选择的分类仅对不改正文时生效）。",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkFaint,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        if (isAdmin) {
            Spacer(Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("共享给所有账号", style = MaterialTheme.typography.bodyMedium, color = WbColors.Ink)
                    Text(
                        "所有账号可见，不可修改",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                    )
                }
                WbSwitch(checked = shared, onCheckedChange = { shared = it })
            }
        }
        localError?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = WbColors.Danger,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        ) {
            Spacer(Modifier.weight(1f))
            WbButton(onClick = onDismiss, enabled = !saving, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                Text("取消", color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            WbButton(
                onClick = {
                    if (saving) return@WbButton
                    val body = text.trim()
                    if (body.isBlank()) {
                        localError = "正文不能为空"
                    } else {
                        scope.launch {
                            saving = true
                            localError = null
                            try {
                                val categoryArg = if (
                                    isPositivePrompt && category.isNotBlank() && category != initial?.category
                                ) category else null
                                onSave(body, label.trim(), kind, if (isAdmin) shared else null, categoryArg)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                localError = e.message ?: "保存失败"
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
                enabled = !saving,
                filled = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    if (saving) "保存中…" else "保存",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
      }
    }
}
