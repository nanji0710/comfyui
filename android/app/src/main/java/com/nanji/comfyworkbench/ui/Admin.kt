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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanji.comfyworkbench.data.DeviceInfo
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.RemoteInfo
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.TokenInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import kotlinx.coroutines.launch

/** 管理页：单页分组 + 行右侧实时摘要 + 就地展开的设备/令牌卡。 */
@Composable
fun AdminRoot(
    api: WorkbenchApi,
    isAdmin: Boolean,
    serverLabel: String,
    onOpenSettings: () -> Unit,
) {
    if (!isAdmin) return

    var devices by remember { mutableStateOf<List<DeviceInfo>>(emptyList()) }
    var tokens by remember { mutableStateOf<List<TokenInfo>>(emptyList()) }
    var templates by remember { mutableStateOf<List<TemplateInfo>>(emptyList()) }
    var runs by remember { mutableStateOf<List<QueueRun>>(emptyList()) }
    var remote by remember { mutableStateOf<RemoteInfo?>(null) }
    var inviteLink by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(0L) }
    var reload by remember { mutableStateOf(0) }

    var openDevices by remember { mutableStateOf(true) }
    var openTokens by remember { mutableStateOf(false) }
    var openRemote by remember { mutableStateOf(false) }
    var openTemplates by remember { mutableStateOf(false) }

    var picking by remember { mutableStateOf<DeviceInfo?>(null) }
    var rename by remember { mutableStateOf<TemplateInfo?>(null) }
    var renameText by remember { mutableStateOf("") }
    var creatingToken by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        loading = true
        try {
            runCatching { api.devices() }.onSuccess { devices = it }.onFailure { error = it.message }
            runCatching { api.tokens() }.onSuccess { (list, link) -> tokens = list; inviteLink = link }
                .onFailure { error = it.message }
            runCatching { api.templates().first }.onSuccess { templates = it }
            runCatching { api.runs(20) }.onSuccess { runs = it }
            runCatching { api.remote() }.onSuccess { remote = it }
            updatedAt = System.currentTimeMillis()
        } finally {
            loading = false
        }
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

    val pending = devices.count { it.status == "pending" }
    val running = runs.count { it.status == "running" || it.status == "queued" }
    val remaining = tokens.sumOf { t -> (t.quota ?: 0) - t.used }.coerceAtLeast(0)
    val remoteOn = remote?.status == "running"

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            AdminHero(
                online = remoteOn,
                devices = devices.size,
                tokens = tokens.size,
                templates = templates.size,
                loading = loading,
                updatedAt = updatedAt,
                onRefresh = { if (!loading) reload += 1 },
            )
        }

        item { SectionLabel("访问与权限") }

        item {
            AdminRow(
                icon = "📱",
                title = "设备授权",
                summary = buildString {
                    if (pending > 0) append("$pending 待确认 · ")
                    append("${devices.size} 台")
                },
                warn = pending > 0,
                expanded = openDevices,
                onClick = { openDevices = !openDevices },
            )
        }
        if (openDevices) {
            items(devices, key = { it.id }) { d ->
                DeviceCard(
                    device = d,
                    onApprove = { act { api.deviceAction(d.id, "approve") } },
                    onReject = { act { api.deviceAction(d.id, "reject") } },
                    onRevoke = { act { api.deleteDevice(d.id) } },
                    onToggleAdmin = { act { api.updateDevice(d.id, admin = !d.admin) } },
                    onPickTemplates = { picking = d },
                )
            }
            if (devices.isEmpty()) {
                item { HintRow("还没有设备连过来：手机打开工作台点「配对」即可。") }
            }
        }

        item {
            AdminRow(
                icon = "🎟️",
                title = "邀请令牌",
                summary = "${tokens.size} 个 · 剩 $remaining 张",
                expanded = openTokens,
                onClick = { openTokens = !openTokens },
            )
        }
        if (openTokens) {
            item {
                val clipboard = LocalClipboardManager.current
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassButton(onClick = { creatingToken = true }, filled = true) {
                        Text("＋ 新建令牌", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    if (inviteLink.isNotBlank()) {
                        GlassChip("复制入口", false) {
                            clipboard.setText(AnnotatedString(inviteLink))
                        }
                    }
                }
            }
            items(tokens, key = { it.id }) { t ->
                TokenCard(
                    token = t,
                    inviteLink = inviteLink,
                    onReset = { act { api.resetToken(t.id) } },
                    onClear = { act { api.clearTokenUsage(t.id) } },
                    onDelete = { act { api.deleteToken(t.id) } },
                )
            }
            if (tokens.isEmpty()) item { HintRow("还没有令牌：公网试用要靠它邀请别人。") }
        }

        item { SectionLabel("发布与运行") }

        item {
            AdminRow(
                icon = "🌐",
                title = "公网试用",
                summary = when {
                    remoteOn -> "● 已开 · ${remote?.provider.orEmpty()}"
                    remote?.status == "starting" -> "正在建立…"
                    remote?.status == "error" -> "失败"
                    else -> "已关闭"
                },
                warn = remote?.status == "error",
                expanded = openRemote,
                onClick = { openRemote = !openRemote },
            )
        }
        if (openRemote) {
            item {
                RemotePanel(
                    info = remote,
                    onStart = { provider -> act { api.remoteStart(provider) } },
                    onStop = { act { api.remoteStop() } },
                )
            }
        }

        item {
            AdminRow(
                icon = "🗂️",
                title = "模板管理",
                summary = "${templates.size} 个工作流",
                expanded = openTemplates,
                onClick = { openTemplates = !openTemplates },
            )
        }
        if (openTemplates) {
            items(templates, key = { it.id }) { tpl ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                tpl.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${tpl.paramCount} 个参数 · ${formatTime(tpl.updatedAt)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                            )
                        }
                        GlassChip("重命名", false) { rename = tpl; renameText = tpl.name }
                        Spacer(Modifier.width(6.dp))
                        GlassChip("删除", false) { act { api.deleteTemplate(tpl.id) } }
                    }
                }
            }
        }

        item { SectionLabel("运行状态") }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("生成队列", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            if (runs.isEmpty()) "还没有任务" else "最近 ${runs.size} 条",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                    }
                    Text(
                        if (running > 0) "$running 个在跑" else "空闲",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (running > 0) Color(0xFF4A8FD6) else TextMuted,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        error?.let { item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) } }

        item { SectionLabel("本机") }

        item {
            AdminRow(
                icon = "⚙️",
                title = "服务器与口令",
                summary = serverLabel.removePrefix("http://").removePrefix("https://"),
                expanded = false,
                onClick = onOpenSettings,
            )
        }
    }

    /* ── 弹层 ── */

    picking?.let { device ->
        val selected = remember(device.id) { mutableStateOf(device.templates?.toMutableSet() ?: mutableSetOf()) }
        val all = remember(device.id) { mutableStateOf(device.templates == null) }
        TemplatePickerSheet(
            templates = templates,
            selected = selected.value,
            all = all.value,
            onToggleAll = { on -> all.value = on; if (on) selected.value.clear() },
            onToggle = { id -> if (id in selected.value) selected.value.remove(id) else selected.value.add(id) },
            onDismiss = { picking = null },
            onSave = {
                val value: List<String>? = if (all.value) null else selected.value.toList()
                picking = null
                act { api.updateDevice(device.id, templates = value) }
            },
        )
    }

    if (creatingToken) {
        CreateTokenSheet(
            onDismiss = { creatingToken = false },
            onCreate = { token, label, days, images ->
                creatingToken = false
                act { api.createToken(token, label, days, images) }
            },
        )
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
                    if (name.isNotBlank()) act { api.renameTemplate(tpl.id, name) }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } },
        )
    }

    BackHandler(enabled = picking != null || creatingToken || rename != null) {
        picking = null
        creatingToken = false
        rename = null
    }
}

/* ───────────────────────── 概览卡 ───────────────────────── */

@Composable
private fun AdminHero(
    online: Boolean,
    devices: Int,
    tokens: Int,
    templates: Int,
    loading: Boolean,
    updatedAt: Long,
    onRefresh: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF4FB492), Color(0xFF3F9E86))))
            .padding(18.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFCFF6E7)))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (online) "公网试用已开启" else "仅供本机 / 局域网使用",
                    color = Color(0xFFEAFBF4),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                RefreshChip(loading, onRefresh)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                HeroStat(devices.toString(), "设备")
                HeroStat(tokens.toString(), "令牌")
                HeroStat(templates.toString(), "工作流")
            }
            if (updatedAt > 0) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "最近刷新 ${formatClock(updatedAt)}",
                    color = Color(0x99EAFBF4),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun HeroStat(value: String, label: String) {
    Column {
        Text(value, color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(label, color = Color(0xCCEAFBF4), style = MaterialTheme.typography.bodySmall)
    }
}

/* ───────────────────────── 分组 / 行 ───────────────────────── */

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = TextMuted,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun AdminRow(
    icon: String,
    title: String,
    summary: String,
    expanded: Boolean,
    onClick: () -> Unit,
    warn: Boolean = false,
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(0xFFE1F3EA)),
                contentAlignment = Alignment.Center,
            ) { Text(icon, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (warn) StatusWarn else TextMuted,
            )
            Spacer(Modifier.width(6.dp))
            Text(if (expanded) "⌃" else "›", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun HintRow(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = TextMuted,
        modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp),
    )
}

/* ───────────────────────── 设备卡 ───────────────────────── */

@Composable
private fun DeviceCard(
    device: DeviceInfo,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onRevoke: () -> Unit,
    onToggleAdmin: () -> Unit,
    onPickTemplates: () -> Unit,
) {
    val approved = device.status == "approved"
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Color(0xFFD9F0E7)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    device.name.trim().take(1).ifBlank { "?" },
                    color = AccentLight,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        device.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (device.admin) {
                        Spacer(Modifier.width(6.dp))
                        Badge("管理员", Color(0xFF3FA98A))
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(
                        device.addr.takeIf { it.isNotBlank() },
                        device.templates?.let { "${it.size} 个可见工作流" } ?: "全部工作流",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Badge(if (approved) "已授权" else "待确认", if (approved) Color(0xFF3FA98A) else Color(0xFFD19A3C))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!approved) {
                GlassChip("允许", true, onClick = onApprove)
                GlassChip("拒绝", false, onClick = onReject)
            } else {
                GlassChip("撤销", false, onClick = onRevoke)
                GlassChip(if (device.admin) "取消管理员" else "设为管理员", device.admin, onClick = onToggleAdmin)
            }
            GlassChip("可见工作流", false, onClick = onPickTemplates)
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.13f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
    }
}

/* ───────────────────────── 令牌卡 ───────────────────────── */

@Composable
private fun TokenCard(
    token: TokenInfo,
    inviteLink: String,
    onReset: () -> Unit,
    onClear: () -> Unit,
    onDelete: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val quota = token.quota
    val fraction = if (quota == null || quota <= 0) 0f else (token.used.toFloat() / quota).coerceIn(0f, 1f)
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    token.label.ifBlank { token.token },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    token.token,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                    maxLines = 1,
                )
            }
            Badge(
                when {
                    token.expired -> "已过期"
                    token.exhausted -> "已用完"
                    token.deviceId != null -> "使用中"
                    else -> "未领用"
                },
                when {
                    token.expired || token.exhausted -> Color(0xFFD1584F)
                    token.deviceId != null -> Color(0xFF3FA98A)
                    else -> Color(0xFF8A9A92)
                },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFFE3EFE8)),
            ) {
                if (fraction > 0f) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (fraction >= 1f) Color(0xFFD1584F) else Color(0xFF5BBFA0)),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                quota?.let { "${token.used}/$it 张" } ?: "不限张数",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassChip("复制邀请", false) {
                clipboard.setText(
                    AnnotatedString(
                        "${inviteLink.ifBlank { "（公网未开启）" }}/workbench\n令牌：${token.token}",
                    )
                )
            }
            if (token.deviceId != null) GlassChip("重置", false, onClick = onReset)
            if (token.used > 0) GlassChip("清零", false, onClick = onClear)
            GlassChip("删除", false, onClick = onDelete)
        }
    }
}

/* ───────────────────────── 公网面板 ───────────────────────── */

@Composable
private fun RemotePanel(
    info: RemoteInfo?,
    onStart: (String) -> Unit,
    onStop: () -> Unit,
) {
    var provider by remember { mutableStateOf(info?.provider?.takeIf { it.isNotBlank() } ?: "tailscale") }
    val clipboard = LocalClipboardManager.current
    val status = info?.status.orEmpty()

    GlassCard(Modifier.fillMaxWidth()) {
        Text("线路", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("tailscale" to "Funnel", "cloudflare" to "Cloudflare", "localhost-run" to "localhost.run", "auto" to "自动")
                .forEach { (value, label) ->
                    GlassChip(label, provider == value, onClick = { provider = value })
                }
        }
        Spacer(Modifier.height(12.dp))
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
        info?.enableUrl?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            Text("Funnel 未开启，先去后台启用：$it", style = MaterialTheme.typography.bodySmall, color = StatusWarn)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton(onClick = { onStart(provider) }, filled = true) {
                Text("开启", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            GlassButton(onClick = onStop) { Text("关闭", color = TextMuted) }
        }
    }
}

/* ───────────────────────── 新建令牌 ───────────────────────── */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateTokenSheet(
    onDismiss: () -> Unit,
    onCreate: (token: String, label: String, days: Int?, images: Int?) -> Unit,
) {
    var token by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("") }
    var images by remember { mutableStateOf("") }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("新建邀请令牌", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text("填了有效期/张数才是试用：过期或张数用完会自动停。", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(token, { token = it }, label = { Text("令牌") }, placeholder = { Text("留空自动生成") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(label, { label = it }, label = { Text("备注（给谁用）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    days,
                    { days = it.filter(Char::isDigit) },
                    label = { Text("有效天数") },
                    placeholder = { Text("空=永久") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    images,
                    { images = it.filter(Char::isDigit) },
                    label = { Text("张数上限") },
                    placeholder = { Text("空=不限") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(onClick = { onCreate(token.trim(), label.trim(), days.toIntOrNull(), images.toIntOrNull()) }, filled = true) {
                    Text("创建", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                GlassButton(onClick = onDismiss) { Text("取消", color = TextMuted) }
            }
        }
    }
}

/* ───────────────────────── 可见工作流 ───────────────────────── */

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
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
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
