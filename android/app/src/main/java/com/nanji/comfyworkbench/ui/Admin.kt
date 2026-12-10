package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.nanji.comfyworkbench.data.DeviceInfo
import com.nanji.comfyworkbench.data.RemoteInfo
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.TokenInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import kotlinx.coroutines.launch

private enum class AdminRoute { Home, Devices, Tokens, Remote, Templates }

@Composable
fun AdminRoot(api: WorkbenchApi, isAdmin: Boolean) {
    if (!isAdmin) {
        NotAdminCard()
        return
    }
    var route by remember { mutableStateOf(AdminRoute.Home) }
    BackHandler(enabled = route != AdminRoute.Home) { route = AdminRoute.Home }
    val back: () -> Unit = { route = AdminRoute.Home }
    when (route) {
        AdminRoute.Home -> AdminHome(api) { route = it }
        AdminRoute.Devices -> DevicesAdmin(api, back)
        AdminRoute.Tokens -> TokensAdmin(api, back)
        AdminRoute.Remote -> RemoteAdmin(api, back)
        AdminRoute.Templates -> TemplatesAdmin(api, back)
    }
}

@Composable
private fun NotAdminCard() {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("需要管理员设备", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "在电脑管理页「设备授权」里把手机勾成管理员，然后回这里下拉刷新。",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }
    }
}

@Composable
private fun SectionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(Color(0xF7FFFFFF), RoundedCornerShape(18.dp))
            .then(Modifier)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xF7FFFFFF), RoundedCornerShape(18.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            GlassChip("进入", false, onClick = onClick)
        }
    }
}

@Composable
private fun AdminHome(api: WorkbenchApi, onRoute: (AdminRoute) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("管理", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text("只有管理员设备能进；普通设备这里只读。", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        Spacer(Modifier.height(14.dp))
        SectionRow("设备授权", "允许 / 拒绝 / 撤销 / 管理员 / 可见工作流") { onRoute(AdminRoute.Devices) }
        SectionRow("邀请令牌", "新建（有效期 + 张数）、改额度、重置、删除") { onRoute(AdminRoute.Tokens) }
        SectionRow("公网试用", "Tailscale Funnel / Cloudflare / localhost.run") { onRoute(AdminRoute.Remote) }
        SectionRow("模板", "重命名 / 删除") { onRoute(AdminRoute.Templates) }
    }
}

/* ───────── 设备 ───────── */

@Composable
private fun DevicesAdmin(api: WorkbenchApi, onBack: () -> Unit) {
    var devices by remember { mutableStateOf<List<DeviceInfo>>(emptyList()) }
    var templates by remember { mutableStateOf<List<TemplateInfo>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var picking by remember { mutableStateOf<DeviceInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        runCatching { api.devices() }.onSuccess { devices = it }.onFailure { error = it.message }
        runCatching { api.templates().first }.onSuccess { templates = it }
    }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                reload += 1
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { BackRow("设备授权", onBack) }
        items(devices, key = { it.id }) { d ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            listOfNotNull(d.addr.takeIf { it.isNotBlank() }, if (d.admin) "管理员" else null).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                    }
                    Text(
                        if (d.status == "approved") "已授权" else "待确认",
                        color = if (d.status == "approved") StatusOk else StatusWarn,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d.status == "pending") {
                        GlassChip("允许", true) { act { api.deviceAction(d.id, "approve") } }
                        GlassChip("拒绝", false) { act { api.deviceAction(d.id, "reject") } }
                    } else {
                        GlassChip("撤销", false) { act { api.deleteDevice(d.id) } }
                    }
                    GlassChip(if (d.admin) "取消管理员" else "设为管理员", d.admin) {
                        act { api.updateDevice(d.id, admin = !d.admin) }
                    }
                    GlassChip("可见工作流", false) { picking = d }
                }
            }
        }
        error?.let { item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) } }
    }

    picking?.let { device ->
        val selected = remember(device.id) { mutableStateOf(device.templates?.toMutableSet() ?: mutableSetOf()) }
        val all = remember(device.id) { mutableStateOf(device.templates == null) }
        TemplatePickerSheet(
            templates = templates,
            selected = selected.value,
            all = all.value,
            onToggleAll = { on -> all.value = on; if (on) selected.value.clear() },
            onToggle = { id ->
                if (id in selected.value) selected.value.remove(id) else selected.value.add(id)
            },
            onDismiss = { picking = null },
            onSave = {
                val value: List<String>? = if (all.value) null else selected.value.toList()
                picking = null
                act { api.updateDevice(device.id, templates = value) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TemplatePickerSheet(
    templates: List<TemplateInfo>,
    selected: Set<String>,
    all: Boolean,
    onToggleAll: (Boolean) -> Unit,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            Text("可见工作流", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = all, onCheckedChange = { onToggleAll(it) })
                Text("全部（新发布的自动可见）", style = MaterialTheme.typography.bodyMedium)
            }
            templates.forEach { tpl ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = all || tpl.id in selected, enabled = !all, onCheckedChange = { onToggle(tpl.id) })
                    Text(tpl.name, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassChip("取消", false, onClick = onDismiss)
                GlassChip("保存", true, onClick = onSave)
            }
        }
    }
}

/* ───────── 令牌 ───────── */

@Composable
private fun TokensAdmin(api: WorkbenchApi, onBack: () -> Unit) {
    var tokens by remember { mutableStateOf<List<TokenInfo>>(emptyList()) }
    var link by remember { mutableStateOf("") }
    var newToken by remember { mutableStateOf("") }
    var newLabel by remember { mutableStateOf("") }
    var newDays by remember { mutableStateOf("") }
    var newImages by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        runCatching { api.tokens() }
            .onSuccess { (list, url) -> tokens = list; link = url }
            .onFailure { error = it.message }
    }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                reload += 1
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { BackRow("邀请令牌", onBack) }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("新建令牌", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(newToken, { newToken = it }, label = { Text("令牌（自定义）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(newLabel, { newLabel = it }, label = { Text("备注（给谁用）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newDays, { newDays = it.filter(Char::isDigit) }, label = { Text("有效天数") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(newImages, { newImages = it.filter(Char::isDigit) }, label = { Text("张数上限") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                GlassChip("添加", true) {
                    act {
                        api.createToken(
                            newToken.trim(),
                            newLabel.trim(),
                            newDays.toIntOrNull(),
                            newImages.toIntOrNull(),
                        )
                        newToken = ""
                        newLabel = ""
                        newDays = ""
                        newImages = ""
                    }
                }
            }
        }
        item {
            Text(
                if (link.isBlank()) "公网未开启：令牌要先开公网才能建" else "当前公网：$link",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }
        items(tokens, key = { it.id }) { t ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.token, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            listOfNotNull(
                                t.label.takeIf { it.isNotBlank() },
                                if (t.quota == null) "不限张数" else "${t.used}/${t.quota} 张",
                                if (t.deviceId == null) "未领用" else "已绑 ${t.deviceName}",
                                if (t.expired) "已过期" else if (t.exhausted) "已用完" else null,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip("复制邀请", false) {
                        clipboard.setText(AnnotatedString("${link}/workbench\n令牌：${t.token}"))
                    }
                    if (t.deviceId != null) GlassChip("重置", false) { act { api.resetToken(t.id) } }
                    if (t.used > 0) GlassChip("清零", false) { act { api.clearTokenUsage(t.id) } }
                    GlassChip("删除", false) { act { api.deleteToken(t.id) } }
                }
            }
        }
        error?.let { item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) } }
    }
}

/* ───────── 公网 ───────── */

@Composable
private fun RemoteAdmin(api: WorkbenchApi, onBack: () -> Unit) {
    var info by remember { mutableStateOf<RemoteInfo?>(null) }
    var provider by remember { mutableStateOf("tailscale") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        runCatching { api.remote() }
            .onSuccess { info = it; if (it.provider.isNotBlank()) provider = it.provider }
            .onFailure { error = it.message }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { BackRow("公网试用", onBack) }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("线路", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("tailscale" to "Funnel", "cloudflare" to "Cloudflare", "localhost-run" to "localhost.run", "auto" to "自动")
                        .forEach { (value, label) ->
                            GlassChip(label, provider == value) { provider = value }
                        }
                }
                Spacer(Modifier.height(10.dp))
                val status = info?.status.orEmpty()
                Text(
                    when (status) {
                        "running" -> "已开启：${info?.url.orEmpty()}"
                        "starting" -> "正在建立隧道…"
                        "error" -> "失败：${info?.error.orEmpty()}"
                        else -> "当前关闭"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status == "error") StatusDanger else TextMuted,
                )
                if (status == "running" && !info?.url.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    GlassChip("复制地址", false) { clipboard.setText(AnnotatedString(info?.url.orEmpty())) }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip(if (busy) "开启中…" else "开启", true) {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                try {
                                    api.remoteStart(provider)
                                    info = runCatching { api.remote() }.getOrDefault(info ?: RemoteInfo("", "", provider, "", ""))
                                } catch (e: Exception) {
                                    error = e.message
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                    GlassChip("关闭", false) {
                        scope.launch {
                            try {
                                api.remoteStop()
                                info = runCatching { api.remote() }.getOrDefault(info ?: RemoteInfo("", "", provider, "", ""))
                            } catch (e: Exception) {
                                error = e.message
                            }
                        }
                    }
                }
                info?.enableUrl?.takeIf { it.isNotBlank() }?.let { url ->
                    Spacer(Modifier.height(8.dp))
                    Text("Funnel 未开启，先去后台启用：", style = MaterialTheme.typography.bodySmall, color = StatusWarn)
                    Text(url, style = MaterialTheme.typography.bodySmall, color = AccentLight)
                }
            }
        }
        error?.let { item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) } }
    }
}

/* ───────── 模板 ───────── */

@Composable
private fun TemplatesAdmin(api: WorkbenchApi, onBack: () -> Unit) {
    var templates by remember { mutableStateOf<List<TemplateInfo>>(emptyList()) }
    var rename by remember { mutableStateOf<TemplateInfo?>(null) }
    var renameText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        runCatching { api.templates().first }.onSuccess { templates = it }.onFailure { error = it.message }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { BackRow("模板", onBack) }
        items(templates, key = { it.id }) { tpl ->
            GlassCard(Modifier.fillMaxWidth()) {
                Text(tpl.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("${tpl.paramCount} 个参数", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip("重命名", false) { rename = tpl; renameText = tpl.name }
                    GlassChip("删除", false) {
                        scope.launch {
                            try {
                                api.deleteTemplate(tpl.id)
                                reload += 1
                            } catch (e: Exception) {
                                error = e.message
                            }
                        }
                    }
                }
            }
        }
        error?.let { item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) } }
    }

    rename?.let { tpl ->
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("重命名模板") },
            text = { OutlinedTextField(renameText, { renameText = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val name = renameText.trim()
                    rename = null
                    if (name.isNotBlank()) {
                        scope.launch {
                            try {
                                api.renameTemplate(tpl.id, name)
                                reload += 1
                            } catch (e: Exception) {
                                error = e.message
                            }
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun BackRow(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlassChip("‹ 返回", false, onClick = onBack)
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}
