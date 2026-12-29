package com.nanji.comfyworkbench.ui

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nanji.comfyworkbench.data.PromptCategories
import com.nanji.comfyworkbench.data.PromptPack
import com.nanji.comfyworkbench.data.PromptThemeOption
import com.nanji.comfyworkbench.data.WorkbenchApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/* ───────────────────────── 抽卡主题选择（底部弹层） ───────────────────────── */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptThemePackSheet(
    packs: List<PromptPack>,
    themes: List<PromptThemeOption>,
    selectedChoice: String,
    onSelect: (String) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    WbBottomSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                Text(
                    "抽卡主题",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = WbColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                NavTextButton(text = "管理主题", onClick = onManage)
            }
            Spacer(Modifier.height(4.dp))
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 430.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "random-theme") {
                    ThemePackOptionCard(
                        title = "随机主题",
                        subtitle = "",
                        summary = null,
                        shared = false,
                        selected = selectedChoice.isBlank(),
                        onClick = { onSelect("") },
                    )
                }
                if (themes.isNotEmpty()) {
                    item(key = "themes-title") {
                        Text(
                            "词库主题",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.InkFaint,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                        )
                    }
                    items(themes, key = { "theme-${it.label}" }) { theme ->
                        val summary = buildString {
                            append(theme.count).append(" 条")
                            if (theme.categories.isNotEmpty()) {
                                append(" · ").append(theme.categories.size).append(" 个分类")
                            }
                        }
                        ThemePackOptionCard(
                            title = theme.label,
                            subtitle = "",
                            summary = summary,
                            shared = false,
                            selected = selectedChoice == "theme:${theme.label}",
                            onClick = { onSelect("theme:${theme.label}") },
                        )
                    }
                }
                if (packs.isNotEmpty()) {
                    item(key = "packs-title") {
                        Text(
                            "搭配主题",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.InkFaint,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                        )
                    }
                    items(packs, key = { it.id }) { pack ->
                        val summary = buildString {
                            pack.slots.take(5).forEachIndexed { index, slot ->
                                if (index > 0) append(" · ")
                                append(slot.label).append(" ").append(slot.items.size)
                            }
                            if (pack.slots.size > 5) append(" · …")
                            if (pack.supplements.isNotEmpty()) {
                                if (isNotEmpty()) append(" · ")
                                append("补充 ").append(pack.supplements.size)
                            }
                        }
                        ThemePackOptionCard(
                            title = pack.name,
                            subtitle = pack.description.ifBlank {
                                if (pack.slots.isEmpty()) "只有固定补充" else "含 ${pack.slots.size} 个分类 · ${pack.slots.sumOf { it.items.size }} 条候选"
                            },
                            summary = summary,
                            shared = pack.shared,
                            selected = selectedChoice == "pack:${pack.id}",
                            onClick = { onSelect("pack:${pack.id}") },
                        )
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun ThemePackOptionCard(
    title: String,
    subtitle: String,
    summary: String?,
    shared: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(15.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.background(WbColors.BlueSoft, shape)
                        .border(1.dp, WbColors.Blue.copy(alpha = 0.42f), shape)
                } else {
                    Modifier.liquidGlass(shape, WbTone.Surface, elevation = 2.dp)
                }
            )
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (selected) WbColors.BlueDeep else WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (shared) {
                Spacer(Modifier.width(6.dp))
                IosPill("共享", WbColors.WarnInk, WbColors.OrangeSoft)
            }
            if (selected) {
                Spacer(Modifier.width(6.dp))
                WbIconView(WbIcon.Check, Modifier.size(15.dp), tint = WbColors.BlueDeep)
            }
        }
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = WbColors.InkSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!summary.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                summary,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* ───────────────────────── 存为搭配（轻量弹窗） ───────────────────────── */

@Composable
fun SavePromptPackDialog(
    text: String,
    templateName: String,
    isAdmin: Boolean,
    saving: Boolean,
    error: String?,
    onSave: (name: String, description: String, template: String, shared: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var template by remember(templateName) { mutableStateOf(templateName) }
    var shared by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    WbBottomSheet(onDismiss = { if (!saving) onDismiss() }) {
      Column(
          Modifier
              .fillMaxWidth()
              .imePadding()
              .heightIn(max = 540.dp)
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 20.dp),
      ) {
        Text(
            "存为搭配主题",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
        )
        Spacer(Modifier.height(10.dp))
        WbTextField(
            value = name,
            onValueChange = { name = it; localError = null },
            label = "主题名称",
            placeholder = "例如：夏日海边人像",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(6.dp))
        if (text.isBlank()) {
            Text(
                "当前正向提示词为空：请先填写或先抽卡再保存。",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.Danger,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        } else {
            Text(
                "当前内容 ${text.length} 字",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkFaint,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(interactionSource = null, indication = null) { advanced = !advanced }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "更多设置（描述 / 工作流 / 共享）",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.BlueDeep,
                modifier = Modifier.weight(1f),
            )
            WbIconView(
                if (advanced) WbIcon.ChevronDown else WbIcon.ChevronRight,
                Modifier.size(14.dp),
                tint = WbColors.InkSoft,
            )
        }
        if (advanced) {
            Spacer(Modifier.height(6.dp))
            WbTextField(
                value = description,
                onValueChange = { description = it },
                label = "描述（可选）",
                placeholder = "这套搭配适合什么画面",
                minLines = 2,
                maxLines = 3,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Spacer(Modifier.height(8.dp))
            WbTextField(
                value = template,
                onValueChange = { template = it },
                label = "适用工作流（可选，留空 = 通用）",
                singleLine = true,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            if (isAdmin) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("共享给所有账号", style = MaterialTheme.typography.bodyMedium, color = WbColors.Ink)
                        Text(
                            "所有账号可见可用，只有管理员能改",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkFaint,
                        )
                    }
                    WbSwitch(checked = shared, onCheckedChange = { shared = it })
                }
            }
        }
        val message = localError ?: error
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = WbColors.Danger,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        ) {
            Spacer(Modifier.weight(1f))
            WbButton(
                onClick = onDismiss,
                enabled = !saving,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("取消", color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            WbButton(
                onClick = {
                    val trimmed = name.trim()
                    when {
                        trimmed.isBlank() -> localError = "请填写主题名称"
                        text.isBlank() -> localError = "当前正向提示词为空，无法保存"
                        else -> {
                            localError = null
                            onSave(trimmed, description.trim(), template.trim(), shared)
                        }
                    }
                },
                enabled = !saving && name.isNotBlank() && text.isNotBlank(),
                filled = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Text(
                        "保存搭配",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
      }
    }
}

/* ───────────────────────── 搭配主题管理（二级页面） ───────────────────────── */

/** 全屏二级页覆盖层：沿用 Dialog 窗口，返回键由 onBack 统一处理。 */
@Composable
fun PromptPackManagerOverlay(
    api: WorkbenchApi,
    isAdmin: Boolean,
    packs: List<PromptPack>,
    themes: List<PromptThemeOption>,
    currentTemplate: String,
    onChanged: () -> Unit,
    onBack: () -> Unit,
) {
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(WbColors.Bg)) {
            PromptPackManagerScreen(
                api = api,
                isAdmin = isAdmin,
                packs = packs,
                themes = themes,
                currentTemplate = currentTemplate,
                onChanged = onChanged,
                onBack = onBack,
            )
        }
    }
}

@Composable
fun PromptPackManagerScreen(
    api: WorkbenchApi,
    isAdmin: Boolean,
    packs: List<PromptPack>,
    themes: List<PromptThemeOption>,
    currentTemplate: String,
    onChanged: () -> Unit,
    onBack: () -> Unit,
) {
    var list by remember { mutableStateOf(packs) }
    var themeOptions by remember { mutableStateOf(themes) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PromptPack?>(null) }
    var deleting by remember { mutableStateOf<PromptPack?>(null) }
    var deletingBusy by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        loading = true
        error = null
        try {
            val catalog = api.promptPacks()
            list = catalog.packs
            themeOptions = catalog.themes
            error = null
            onChanged()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "读取抽卡主题失败：${e.message ?: "网络错误"}"
        }
        loading = false
    }

    Column(Modifier.fillMaxSize().background(WbColors.Bg)) {
        IosNavBar(
            title = "抽卡主题管理",
            backLabel = "返回",
            onBack = onBack,
            trailing = {
                if (tab == 0) NavTextButton(text = "新建", onClick = { creating = true })
            },
        )
        WbSegmented(
            options = listOf("搭配主题 ${list.size}", "词库主题 ${themeOptions.size}"),
            selectedIndex = tab,
            onSelect = { tab = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 4.dp),
        )
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (loading && list.isEmpty() && themeOptions.isEmpty()) {
                items(3, key = { "pack-manager-loading-$it" }) {
                    WbSkeletonCard(height = 118.dp)
                }
            }
            error?.let { message ->
                item(key = "pack-manager-error") {
                    WbCard(Modifier.fillMaxWidth(), onClick = { reload += 1 }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WbIconView(WbIcon.Info, Modifier.size(16.dp), tint = WbColors.Danger)
                            Text(
                                message,
                                style = MaterialTheme.typography.bodySmall,
                                color = WbColors.Danger,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "重试",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.Bold,
                                color = WbColors.Blue,
                            )
                        }
                    }
                }
            }
            if (tab == 0) {
                if (list.isNotEmpty()) {
                    items(list, key = { it.id }) { pack ->
                        PromptPackManagerCard(
                            pack = pack,
                            canManage = pack.canManage != false,
                            onEdit = { editing = pack },
                            onDelete = { deleting = pack },
                        )
                    }
                } else if (!loading && error == null) {
                    item(key = "pack-manager-empty-packs") {
                        EmptyState(
                            icon = WbIcon.Sparkles,
                            title = "还没有搭配主题",
                            message = "把常用的一组提示词保存为搭配主题，抽卡时整套使用。",
                            actionLabel = "新建搭配主题",
                            onAction = { creating = true },
                        )
                    }
                }
            } else {
                if (themeOptions.isNotEmpty()) {
                    items(themeOptions, key = { "manager-theme-${it.label}" }) { theme ->
                        PromptManagerThemeCard(theme)
                    }
                } else if (!loading && error == null) {
                    item(key = "pack-manager-empty-themes") {
                        EmptyState(
                            icon = WbIcon.Book,
                            title = "还没有词库主题",
                            message = "保存正向提示词并完成自动分类后，这里会出现词库主题。",
                        )
                    }
                }
            }
        }
    }

    if (creating || editing != null) {
        val target = editing
        PromptPackEditDialog(
            initial = target,
            isAdmin = isAdmin,
            defaultTemplate = currentTemplate,
            onSubmit = { name, description, template, shared, slots, supplements ->
                if (target == null) {
                    api.createPromptPack(
                        name = name,
                        slots = slots,
                        supplements = supplements,
                        description = description,
                        template = template.ifBlank { null },
                        shared = if (isAdmin) shared else null,
                    )
                } else {
                    api.updatePromptPack(
                        id = target.id,
                        name = name,
                        description = description,
                        template = template,
                        shared = if (isAdmin) shared else null,
                        slots = slots,
                        supplements = supplements,
                    )
                }
                reload += 1
            },
            onDismiss = {
                creating = false
                editing = null
            },
        )
    }

    deleting?.let { pack ->
        WbDialog(
            title = "删除搭配主题「${pack.name}」？",
            message = "删除后这套搭配不再参与抽卡；已填入输入框的提示词不受影响。",
            confirmLabel = "删除",
            danger = true,
            onConfirm = {
                if (!deletingBusy) {
                    deletingBusy = true
                    scope.launch {
                        try {
                            api.deletePromptPack(pack.id)
                            deleting = null
                            reload += 1
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            deleting = null
                            error = e.message ?: "删除失败"
                        } finally {
                            deletingBusy = false
                        }
                    }
                }
            },
            onDismiss = { if (!deletingBusy) deleting = null },
        )
    }
}

@Composable
private fun ManagerSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
        fontWeight = FontWeight.Bold,
        color = WbColors.InkSoft,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@Composable
private fun PromptManagerThemeCard(theme: PromptThemeOption) {
    WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                theme.label,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IosPill("自动", WbColors.BlueDeep, WbColors.BlueSoft)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "${theme.count} 条 · ${theme.categories.size} 个分类",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = WbColors.InkFaint,
        )
        if (theme.categories.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                theme.categories.joinToString(" / "),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = WbColors.InkSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PromptPackManagerCard(
    pack: PromptPack,
    canManage: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                pack.name,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (pack.shared) {
                Spacer(Modifier.width(5.dp))
                IosPill("共享", WbColors.WarnInk, WbColors.OrangeSoft)
            }
            Spacer(Modifier.width(5.dp))
            IosPill(pack.template.ifBlank { "通用" }, WbColors.BlueInk, WbColors.BlueSoft)
        }
        if (pack.description.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                pack.description,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = WbColors.InkSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        if (pack.slots.isNotEmpty()) {
            pack.slots.take(4).forEach { slot ->
                Text(
                    "${slot.label} · ${slot.items.size}：${slot.items.take(2).joinToString(" / ") { it.text }}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    color = WbColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            if (pack.slots.size > 4) {
                Text(
                    "还有 ${pack.slots.size - 4} 个分类…",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkFaint,
                )
            }
        }
        if (pack.supplements.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                "固定补充：${pack.supplements.joinToString("；").take(80)}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                color = WbColors.InkFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (canManage) {
                Text(
                    "共 ${pack.slots.sumOf { it.items.size }} 条候选",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkFaint,
                    modifier = Modifier.weight(1f),
                )
                MiniButton("编辑", onClick = onEdit, color = WbColors.BlueDeep, background = WbColors.BlueSoft)
                Spacer(Modifier.width(5.dp))
                MiniButton("删除", onClick = onDelete, color = WbColors.DangerInk, background = WbColors.RedSoft)
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    WbIconView(WbIcon.Lock, Modifier.size(12.dp), tint = WbColors.InkFaint)
                    Text(
                        "共享只读",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptPackEditDialog(
    initial: PromptPack?,
    isAdmin: Boolean,
    defaultTemplate: String,
    onSubmit: suspend (
        name: String,
        description: String,
        template: String,
        shared: Boolean,
        slots: Map<String, List<String>>,
        supplements: List<String>,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var description by remember(initial?.id) { mutableStateOf(initial?.description.orEmpty()) }
    var template by remember(initial?.id) {
        mutableStateOf(if (initial == null) defaultTemplate else initial.template)
    }
    var shared by remember(initial?.id) { mutableStateOf(initial?.shared == true) }
    var slots by remember(initial?.id) { mutableStateOf(initial?.slotTexts() ?: emptyMap()) }
    var supplements by remember(initial?.id) { mutableStateOf(initial?.supplements ?: emptyList()) }
    var addCategory by remember { mutableStateOf(PromptCategories.positive.first().first) }
    var newCandidate by remember { mutableStateOf("") }
    var newSupplement by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun addCandidate() {
        val text = newCandidate.trim()
        if (text.isBlank()) return
        val category = addCategory
        val current = slots[category].orEmpty()
        if (current.any { it.trim() == text }) {
            error = "这个分类里已经有相同的候选片段"
            return
        }
        if (current.size >= 20) {
            error = "每个分类最多保存 20 条候选"
            return
        }
        slots = slots + (category to (current + text))
        newCandidate = ""
        error = null
    }

    fun addSupplement() {
        val text = newSupplement.trim()
        if (text.isBlank()) return
        if (supplements.any { it.trim() == text }) {
            error = "已经有相同的补充内容"
            return
        }
        if (supplements.size >= 10) {
            error = "最多保存 10 条固定补充"
            return
        }
        supplements = supplements + text
        newSupplement = ""
        error = null
    }

    WbBottomSheet(onDismiss = { if (!saving) onDismiss() }) {
      Column(
          Modifier
              .fillMaxWidth()
              .imePadding()
              .heightIn(max = 540.dp)
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 20.dp),
      ) {
        Text(
            if (initial == null) "新建搭配主题" else "编辑搭配主题",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
        )
        Spacer(Modifier.height(10.dp))
        WbTextField(
            value = name,
            onValueChange = { name = it; error = null },
            label = "名称",
            placeholder = "例如：夏日海边人像",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(8.dp))
        WbTextField(
            value = description,
            onValueChange = { description = it },
            label = "描述（可选）",
            placeholder = "这套搭配适合什么画面",
            minLines = 2,
            maxLines = 3,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(8.dp))
        WbTextField(
            value = template,
            onValueChange = { template = it },
            label = "适用工作流（留空 = 通用）",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        if (isAdmin) {
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("共享给所有账号", style = MaterialTheme.typography.bodyMedium, color = WbColors.Ink)
                    Text(
                        "所有账号可见可用，只有管理员能改",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                    )
                }
                WbSwitch(checked = shared, onCheckedChange = { shared = it })
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "候选片段",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = WbColors.InkSoft,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        PromptCategories.positive.forEach { (key, label) ->
            val items = slots[key].orEmpty()
            if (items.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "$label · ${items.size}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.BlueInk,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                items.forEachIndexed { index, item ->
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            item,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                            color = WbColors.InkSoft,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        MiniButton(
                            "移除",
                            onClick = {
                                val next = items.filterIndexed { i, _ -> i != index }
                                slots = if (next.isEmpty()) slots - key else slots + (key to next)
                            },
                            color = WbColors.DangerInk,
                            background = WbColors.RedSoft,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "添加候选片段",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = WbColors.InkSoft,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PromptCategories.positive.forEach { (key, label) ->
                ChoicePill(
                    label = label,
                    selected = addCategory == key,
                    onClick = { addCategory = key },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.weight(1f)) {
                WbTextField(
                    value = newCandidate,
                    onValueChange = { newCandidate = it; error = null },
                    label = "",
                    placeholder = "输入候选片段…",
                    minLines = 1,
                    maxLines = 3,
                )
            }
            WbButton(
                onClick = { addCandidate() },
                enabled = newCandidate.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("添加", color = WbColors.BlueDeep, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "固定补充（可选，抽卡时原样放在末尾）",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = WbColors.InkSoft,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
        supplements.forEachIndexed { index, item ->
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    item,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = WbColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                MiniButton(
                    "移除",
                    onClick = { supplements = supplements.filterIndexed { i, _ -> i != index } },
                    color = WbColors.DangerInk,
                    background = WbColors.RedSoft,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.weight(1f)) {
                WbTextField(
                    value = newSupplement,
                    onValueChange = { newSupplement = it; error = null },
                    label = "",
                    placeholder = "例如：高画质，8k",
                    minLines = 1,
                    maxLines = 2,
                )
            }
            WbButton(
                onClick = { addSupplement() },
                enabled = newSupplement.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("添加", color = WbColors.BlueDeep, fontWeight = FontWeight.SemiBold)
            }
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = WbColors.Danger,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        ) {
            Spacer(Modifier.weight(1f))
            WbButton(
                onClick = onDismiss,
                enabled = !saving,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("取消", color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            WbButton(
                onClick = {
                    val trimmedName = name.trim()
                    val cleanedSlots = slots.filterValues { values -> values.any { it.isNotBlank() } }
                    when {
                        trimmedName.isBlank() -> error = "请填写主题名称"
                        cleanedSlots.isEmpty() && supplements.isEmpty() -> error = "至少添加一条候选片段或固定补充"
                        else -> {
                            error = null
                            saving = true
                            scope.launch {
                                try {
                                    onSubmit(
                                        trimmedName,
                                        description.trim(),
                                        template.trim(),
                                        shared,
                                        cleanedSlots,
                                        supplements,
                                    )
                                    onDismiss()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message ?: "保存失败，请检查网络"
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    }
                },
                enabled = !saving,
                filled = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Text(
                        "保存",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Spacer(Modifier.height(12.dp))
      }
    }
}
