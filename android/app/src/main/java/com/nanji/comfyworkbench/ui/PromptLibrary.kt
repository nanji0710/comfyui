package com.nanji.comfyworkbench.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanji.comfyworkbench.data.PromptItem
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
 */

/* ───────────────────────── 模板表单：输入框 + 词库入口 ───────────────────────── */

/** 模板表单里每个提示词输入框：输入框下面一行「从提示词库选择」。 */
@Composable
fun PromptInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    minLines: Int,
    maxLines: Int,
    onOpenPicker: () -> Unit,
) {
    Column {
        GlassTextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            placeholder = placeholder,
            minLines = minLines,
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        GlassChip(
            label = "从提示词库选择",
            selected = false,
            leadingIcon = GlassIcon.Book,
            onClick = onOpenPicker,
        )
    }
}

/* ───────────────────────── 选择面板（底部弹层） ───────────────────────── */

/**
 * 「从提示词库选择」面板：按当前字段自动选中正向 / 反向，可搜索、点一条直接填入，
 * 也能把当前输入框里的内容一键存进词库（类型按字段判断）。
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
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        runCatching { api.prompts() }
            .onSuccess {
                library = it
                WorkbenchStore.savePrompts(it)
                error = null
            }
            .onFailure { if (library.isEmpty()) error = "读取词库失败：${it.message ?: "网络错误"}" }
        loading = false
    }

    val keyword = query.trim()
    val visible = remember(library, filter, keyword) {
        library.filter { item ->
            val kindOk = if (filter == "negative") item.isNegative else !item.isNegative
            kindOk && (keyword.isBlank() || listOf(item.text, item.label, item.template)
                .any { it.contains(keyword, ignoreCase = true) })
        }
    }

    /** 把当前输入框内容存进词库：类型跟着字段走，名称自动取正文开头。 */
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
            }.onSuccess {
                savedHint = "已存进词库"
                reload += 1
            }.onFailure { error = "存进词库失败：${it.message ?: "网络错误"}" }
            saving = false
        }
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
                Column(Modifier.weight(1f)) {
                    Text(
                        "从提示词库选择",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = GlassColors.Ink,
                    )
                    Text(
                        "填入：$fieldLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text("${visible.size} 条", style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                GlassChip(
                    label = "正向",
                    selected = filter == "positive",
                    role = Role.RadioButton,
                    onClick = { filter = "positive" },
                )
                Spacer(Modifier.width(8.dp))
                GlassChip(
                    label = "反向",
                    selected = filter == "negative",
                    role = Role.RadioButton,
                    onClick = { filter = "negative" },
                )
                Spacer(Modifier.weight(1f))
                savedHint?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = GlassColors.MintDeep)
                }
            }
            Spacer(Modifier.height(10.dp))
            GlassTextField(
                value = query,
                onValueChange = { query = it },
                label = "搜索",
                placeholder = "搜名称 / 正文 / 来源工作流",
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                GlassButton(
                    onClick = { saveCurrent() },
                    enabled = currentText.isNotBlank() && !saving,
                    filled = true,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        GlassIconView(GlassIcon.Plus, Modifier.size(14.dp), tint = Color.White)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (saving) {
                            "正在保存…"
                        } else {
                            "存进词库（${if (kind == "negative") "反向" else "正向"}）"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                if (currentText.isBlank()) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "先在上面输入框写点内容",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkFaint,
                        maxLines = 1,
                    )
                }
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.Danger,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = GlassColors.MintDeep)
                    Spacer(Modifier.width(8.dp))
                    Text("正在读取词库…", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 400.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { item ->
                    PromptPickRow(item) { onPick(item.text) }
                }
                if (!loading && visible.isEmpty()) {
                    item {
                        Text(
                            if (library.isEmpty()) {
                                "词库还是空的：先把当前输入框的内容存进来，或到「词库」页签新建一条。"
                            } else {
                                "没有匹配的提示词"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkFaint,
                            modifier = Modifier.padding(vertical = 18.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }
}

/** 选择面板里的条目：点一下整行就填进输入框。 */
@Composable
private fun PromptPickRow(item: PromptItem, onClick: () -> Unit) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = GlassColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (item.shared) MiniBadge("共享", GlassColors.Warn)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            item.text,
            style = MaterialTheme.typography.bodySmall,
            color = GlassColors.InkSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "来源：${item.template.ifBlank { "通用" }}",
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ───────────────────────── 词库页签：统一管理 ───────────────────────── */

/** 「词库」页签：所有账号都能进；管理员能管全部，普通账号只能改 / 删自己的。 */
@Composable
fun PromptLibraryScreen(api: WorkbenchApi, isAdmin: Boolean) {
    var library by remember { mutableStateOf(WorkbenchStore.prompts ?: emptyList()) }
    var loading by remember { mutableStateOf(library.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PromptItem?>(null) }
    var deleting by remember { mutableStateOf<PromptItem?>(null) }
    val scope = rememberCoroutineScope()
    val listState = WorkbenchStore.promptScroll

    LaunchedEffect(reload) {
        loading = true
        runCatching { api.prompts() }
            .onSuccess {
                library = it
                WorkbenchStore.savePrompts(it)
                error = null
            }
            .onFailure { error = "读取词库失败：${it.message ?: "网络错误"}" }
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
    val filtered = remember(library, filter, keyword) {
        library.filter { item ->
            val kindOk = when (filter) {
                "positive" -> !item.isNegative
                "negative" -> item.isNegative
                else -> true
            }
            kindOk && (keyword.isBlank() || listOf(item.text, item.label, item.template)
                .any { it.contains(keyword, ignoreCase = true) })
        }
    }
    val positives = filtered.filter { !it.isNegative }
    val negatives = filtered.filter { it.isNegative }
    // 普通账号：shared 的条目一定是管理员设的 → 只读；其余都是自己建的 → 可改
    val canManage: (PromptItem) -> Boolean = { item -> isAdmin || !item.shared }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "提示词库",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = GlassColors.Ink,
                        )
                        Text(
                            "${library.count { !it.isNegative }} 条正向 · ${library.count { it.isNegative }} 条反向" +
                                " · 共享 ${library.count { it.shared }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkSoft,
                        )
                    }
                    GlassButton(
                        onClick = { creating = true },
                        filled = true,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        GlassIconView(GlassIcon.Plus, Modifier.size(16.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("新建", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("all" to "全部", "positive" to "正向", "negative" to "反向").forEach { (key, label) ->
                        GlassChip(
                            label = label,
                            selected = filter == key,
                            role = Role.RadioButton,
                            onClick = { filter = key },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                GlassTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索",
                    placeholder = "搜名称 / 正文 / 来源工作流",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (isAdmin) {
                        "管理员：可编辑 / 删除所有账号的提示词，也能把某条「共享」给所有人。"
                    } else {
                        "普通账号：自己建的才能编辑 / 删除；管理员共享的只能使用。"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassColors.InkFaint,
                )
            }
        }

        if (loading) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GlassColors.MintDeep)
                    Spacer(Modifier.width(10.dp))
                    Text("正在读取词库…", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                }
            }
        }

        error?.let { message ->
            item {
                GlassCard(Modifier.fillMaxWidth(), onClick = { reload += 1 }) {
                    Text(message, style = MaterialTheme.typography.bodySmall, color = GlassColors.Danger)
                    Text("点一下重试", style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
                }
            }
        }

        if (!loading && filtered.isEmpty() && error == null) {
            item {
                GlassHint(
                    if (library.isEmpty()) {
                        "词库还是空的：点「新建」写一条，或在模板表单的提示词输入框里存进来。"
                    } else {
                        "没有匹配的提示词"
                    }
                )
            }
        }

        if (filter == "all") {
            if (positives.isNotEmpty()) item { GlassSectionLabel("正向提示词 · ${positives.size}") }
            items(positives, key = { "p-${it.id}" }) { item ->
                PromptCard(
                    item = item,
                    canManage = canManage(item),
                    onEdit = { editing = item },
                    onDelete = { deleting = item },
                )
            }
            if (negatives.isNotEmpty()) item { GlassSectionLabel("反向提示词 · ${negatives.size}") }
            items(negatives, key = { "n-${it.id}" }) { item ->
                PromptCard(
                    item = item,
                    canManage = canManage(item),
                    onEdit = { editing = item },
                    onDelete = { deleting = item },
                )
            }
        } else {
            items(filtered, key = { it.id }) { item ->
                PromptCard(
                    item = item,
                    canManage = canManage(item),
                    onEdit = { editing = item },
                    onDelete = { deleting = item },
                )
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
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
            onSave = { text, label, kind, shared ->
                creating = false
                editing = null
                act {
                    if (target == null) {
                        api.createPrompt(text = text, label = label, kind = kind, shared = shared)
                    } else {
                        api.updatePrompt(target.id, text = text, label = label, kind = kind, shared = shared)
                    }
                }
            },
        )
    }

    deleting?.let { item ->
        GlassDialog(
            title = "删除这条提示词？",
            message = "「${item.title}」会从词库移除；如果共享过，所有账号都看不到了。",
            confirmLabel = "删除",
            danger = true,
            onConfirm = {
                deleting = null
                act { api.deletePrompt(item.id) }
            },
            onDismiss = { deleting = null },
        )
    }

    BackHandler(enabled = creating || editing != null || deleting != null) {
        creating = false
        editing = null
        deleting = null
    }
}

/** 词库条目卡：名称 / 正反向 / 共享标记 + 正文两行 + 来源工作流 + 编辑删除。 */
@Composable
private fun PromptCard(
    item: PromptItem,
    canManage: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = GlassColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MiniBadge(
                if (item.isNegative) "反向" else "正向",
                if (item.isNegative) GlassColors.Info else GlassColors.MintDeep,
            )
            if (item.shared) {
                Spacer(Modifier.width(6.dp))
                MiniBadge("共享", GlassColors.Warn)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            item.text,
            style = MaterialTheme.typography.bodySmall,
            color = GlassColors.InkSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            buildString {
                append("来源：").append(item.template.ifBlank { "通用" })
                if (item.updatedAt > 0) append(" · 更新于 ").append(formatTime(item.updatedAt))
            },
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (canManage) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassChip(label = "编辑", selected = false, onClick = onEdit)
                GlassChip(label = "删除", selected = false, onClick = onDelete)
            }
        } else if (item.shared) {
            Spacer(Modifier.height(6.dp))
            Text(
                "管理员共享：只能使用，不能修改",
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkFaint,
            )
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
    onSave: (text: String, label: String, kind: String, shared: Boolean?) -> Unit,
) {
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
    var localError by remember { mutableStateOf<String?>(null) }

    GlassDialogSurface(onDismiss = onDismiss) {
        Text(
            if (initial == null) "新建提示词" else "编辑提示词",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        GlassTextField(
            value = text,
            onValueChange = { text = it; localError = null },
            label = "正文",
            placeholder = "正向：描述你想要的画面；反向：不想出现的画面",
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(10.dp))
        GlassTextField(
            value = label,
            onValueChange = { label = it },
            label = "名称（可留空，自动取正文开头）",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            Text("类型", style = MaterialTheme.typography.labelMedium, color = GlassColors.InkSoft)
            Spacer(Modifier.width(12.dp))
            GlassChip(
                label = "正向",
                selected = kind == "positive",
                role = Role.RadioButton,
                onClick = { kind = "positive" },
            )
            Spacer(Modifier.width(8.dp))
            GlassChip(
                label = "反向",
                selected = kind == "negative",
                role = Role.RadioButton,
                onClick = { kind = "negative" },
            )
        }
        if (isAdmin) {
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("共享给所有账号", style = MaterialTheme.typography.bodySmall, color = GlassColors.Ink)
                    Text(
                        "打开后普通账号也能看到并使用（但不能改）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkFaint,
                    )
                }
                GlassSwitch(checked = shared, onCheckedChange = { shared = it })
            }
        }
        localError?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.Danger,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            Spacer(Modifier.weight(1f))
            GlassButton(onClick = onDismiss) {
                Text("取消", color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            GlassButton(
                onClick = {
                    val body = text.trim()
                    if (body.isBlank()) {
                        localError = "正文不能为空"
                    } else {
                        onSave(body, label.trim(), kind, if (isAdmin) shared else null)
                    }
                },
                filled = true,
            ) {
                Text(
                    "保存",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** 卡片角上的小胶囊标签（正反向 / 共享）。 */
@Composable
private fun MiniBadge(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
