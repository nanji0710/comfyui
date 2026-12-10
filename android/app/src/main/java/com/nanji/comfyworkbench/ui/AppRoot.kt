package com.nanji.comfyworkbench.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.nanji.comfyworkbench.data.DeviceInfo
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.ParamSpec
import com.nanji.comfyworkbench.data.RunInfo
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Tab(val label: String, val icon: String) {
    Templates("生成", "🎨"),
    Gallery("图库", "🖼️"),
    Admin("管理", "⚙️"),
}

@Composable
fun AppRoot(api: WorkbenchApi, settings: Settings) {
    var tab by remember { mutableStateOf(Tab.Templates) }
    var isAdmin by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<TemplateDetail?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(settings.baseUrl) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        runCatching { api.me().admin }.onSuccess { isAdmin = it }
    }

    BackHandler(enabled = detail != null) { detail = null }
    BackHandler(enabled = detail == null && showSettings) { showSettings = false }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)) {
                Tab.entries.forEach { item ->
                    if (item == Tab.Admin && !isAdmin) return@forEach
                    NavigationBarItem(
                        selected = tab == item && detail == null && !showSettings,
                        onClick = { tab = item; detail = null; showSettings = false },
                        icon = { Text(item.icon, style = MaterialTheme.typography.titleMedium) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { inner ->
        Column(Modifier.padding(inner).fillMaxSize()) {
            Header(
                title = when {
                    detail != null -> detail!!.name
                    showSettings -> "设置"
                    tab == Tab.Templates -> "工作台"
                    tab == Tab.Gallery -> "图库"
                    else -> "管理"
                },
                showBack = detail != null || showSettings,
                onBack = { if (detail != null) detail = null else showSettings = false },
                onSettings = { showSettings = true },
            )
            Box(Modifier.weight(1f)) {
                when {
                    showSettings -> SettingsScreen(
                        api = api,
                        initial = baseUrl,
                        onSave = { url -> settings.baseUrl = url; baseUrl = url; showSettings = false },
                    )
                    detail != null -> TemplateFormScreen(api, detail!!)
                    tab == Tab.Templates -> TemplatesScreen(api, onOpen = { id ->
                        scope.launch {
                            runCatching { api.template(id) }
                                .onSuccess { detail = it }
                                .onFailure { error = it.message }
                        }
                    })
                    tab == Tab.Gallery -> GalleryScreen(api)
                    else -> AdminScreen(api)
                }
            }
        }
    }

    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            confirmButton = { TextButton(onClick = { error = null }) { Text("知道了") } },
            title = { Text("出错了") },
            text = { Text(message) },
        )
    }
}

@Composable
private fun Header(title: String, showBack: Boolean, onBack: () -> Unit, onSettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            TextButton(onClick = onBack) { Text("←", style = MaterialTheme.typography.titleLarge) }
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).padding(start = if (showBack) 0.dp else 4.dp),
        )
        TextButton(onClick = onSettings) { Text("设置", color = TextMuted) }
    }
}

@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        colors = CardDefaults.cardColors(containerColor = Color(0xB31A1A26)),
        border = BorderStroke(1.dp, Color(0x14FFFFFF)),
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun EmptyState(title: String, hint: String? = null) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TextMuted)
            if (hint != null) {
                Spacer(Modifier.height(6.dp))
                Text(hint, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
    }
}

/* ───────────────────────── 模板列表 ───────────────────────── */

@Composable
private fun TemplatesScreen(api: WorkbenchApi, onOpen: (String) -> Unit) {
    var items by remember { mutableStateOf<List<TemplateInfo>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runCatching { api.templates().first }
            .onSuccess { items = it }
            .onFailure { failed = it.message; items = emptyList() }
    }

    when {
        items == null -> Loading()
        items!!.isEmpty() -> EmptyState(
            if (failed != null) "读取失败" else "还没有模板",
            failed ?: "先在电脑上「发布到工作台」",
        )
        else -> LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items!!, key = { it.id }) { tpl ->
                GlassCard(Modifier.fillMaxWidth(), onClick = { onOpen(tpl.id) }) {
                    Text(tpl.name, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${tpl.paramCount} 个参数 · ${formatTime(tpl.updatedAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                }
            }
        }
    }
}

/* ───────────────────────── 模板表单 + 生成 ───────────────────────── */

@Composable
private fun TemplateFormScreen(api: WorkbenchApi, template: TemplateDetail) {
    val values = remember(template.id) { mutableStateMapOf<String, Any?>() }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableStateOf<RunInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(template.id) {
        template.params.forEach { spec ->
            values[spec.key] = when (spec.type) {
                "number" -> spec.default ?: 0
                "bool" -> spec.default ?: false
                else -> spec.default ?: ""
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            template.params.forEach { spec ->
                ParamField(spec, values[spec.key]) { values[spec.key] = it }
                Spacer(Modifier.height(12.dp))
            }

            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    error = null
                    run = null
                    scope.launch {
                        try {
                            val id = api.generate(template.id, values.toMap(), 1)
                            while (true) {
                                val info = api.run(id)
                                run = info
                                if (info.status != "queued" && info.status != "running") break
                                delay(1500)
                            }
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                enabled = !busy,
            ) {
                Text(if (busy) "生成中…" else "生成", fontWeight = FontWeight.SemiBold)
            }

            error?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall)
            }

            run?.let { info ->
                Spacer(Modifier.height(16.dp))
                Text(
                    when (info.status) {
                        "done" -> "已完成"
                        "error" -> "出错了"
                        "cancelled" -> "已取消"
                        else -> "排队/生成中…"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(8.dp))
                val images = info.items.flatMap { it.images }
                if (images.isNotEmpty()) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        gridItems(images) { image ->
                            AsyncImage(
                                model = api.imageUrl(image, 400),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ParamField(spec: ParamSpec, value: Any?, onChange: (Any?) -> Unit) {
    when (spec.type) {
        "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = value == true, onCheckedChange = { onChange(it) })
        }

        "select" -> {
            var open by remember { mutableStateOf(false) }
            Column {
                Text(spec.label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Box {
                    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                        Text((value as? String).orEmpty().ifBlank { "选择…" })
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        spec.options.forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = {
                                onChange(option)
                                open = false
                            })
                        }
                    }
                }
            }
        }

        "number" -> OutlinedTextField(
            value = value?.toString().orEmpty(),
            onValueChange = { text ->
                onChange(if (spec.integer) text.filter { it.isDigit() || it == '-' } else text.filter { it.isDigit() || it == '-' || it == '.' })
            },
            label = { Text(spec.label) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        else -> OutlinedTextField(
            value = value?.toString().orEmpty(),
            onValueChange = { onChange(it) },
            label = { Text(spec.label) },
            minLines = if (spec.multiline) 3 else 1,
            maxLines = if (spec.multiline) 8 else 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/* ───────────────────────── 图库 ───────────────────────── */

@Composable
private fun GalleryScreen(api: WorkbenchApi) {
    var runs by remember { mutableStateOf<List<GalleryRun>?>(null) }
    var viewer by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runCatching { api.gallery() }
            .onSuccess { runs = it }
            .onFailure { runs = emptyList() }
    }

    val images = remember(runs) { runs?.flatMap { it.images } ?: emptyList() }
    when {
        runs == null -> Loading()
        images.isEmpty() -> EmptyState("图库还是空的", "生成成功的图会出现在这里")
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            gridItems(images) { image ->
                AsyncImage(
                    model = api.imageUrl(image, 360),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(MaterialTheme.shapes.small)
                        .clickable { viewer = api.imageUrl(image, 1280) },
                )
            }
        }
    }

    viewer?.let { url ->
        Dialog(onDismissRequest = { viewer = null }) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color(0xFF101018), MaterialTheme.shapes.large)) {
                AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                TextButton(onClick = { viewer = null }, modifier = Modifier.align(Alignment.TopEnd)) {
                    Text("✕", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/* ───────────────────────── 管理（P1 只读） ───────────────────────── */

@Composable
private fun AdminScreen(api: WorkbenchApi) {
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var devices by remember { mutableStateOf<List<DeviceInfo>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runCatching { api.status() }.onSuccess { status = it }.onFailure { error = it.message }
        runCatching { api.devices() }.onSuccess { devices = it }.onFailure { error = it.message }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("运行状态", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                val queue = status?.optJSONObject("queue")
                val system = status?.optJSONObject("system")
                StatusRow("队列", "${queue?.optInt("running") ?: 0} 运行 / ${queue?.optInt("pending") ?: 0} 排队")
                StatusRow("显卡", system?.optString("device")?.takeIf { it.isNotBlank() } ?: "-")
                StatusRow("CPU", status?.optJSONArray("load")?.optDouble(0)?.let { "${it.toInt()}%" } ?: "-")
            }
        }
        item {
            Text("设备授权", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
        }
        if (devices.isEmpty()) {
            item { Text("暂无设备", color = TextMuted, style = MaterialTheme.typography.bodySmall) }
        } else {
            items(devices, key = { it.id }) { device ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                listOfNotNull(device.addr.takeIf { it.isNotBlank() }, if (device.admin) "管理员" else null).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                            )
                        }
                        Text(
                            if (device.status == "approved") "已授权" else "待确认",
                            color = if (device.status == "approved") StatusOk else StatusWarn,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        item { Text("设备批准/撤销、邀请令牌、公网开关、备份在 P3 接入", color = TextMuted, style = MaterialTheme.typography.bodySmall) }
        error?.let { item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) } }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = TextMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

/* ───────────────────────── 设置 ───────────────────────── */

@Composable
private fun SettingsScreen(
    api: WorkbenchApi,
    initial: String,
    onSave: (String) -> Unit,
) {
    var url by remember { mutableStateOf(initial) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("服务器地址") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Tailscale：http://100.x.y.z:8189\n局域网：http://192.168.x.x:8189",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    busy = true
                    result = null
                    onSave(url.trim())
                    scope.launch {
                        val ok = runCatching { api.health() }.getOrDefault(false)
                        val me = runCatching { api.me() }.getOrNull()
                        result = if (ok && me != null) {
                            "连接成功" + if (me.admin) "（管理员设备）" else "（普通设备）"
                        } else {
                            "连不上：检查 Tailscale 是否连接、ComfyUI 是否在运行"
                        }
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text(if (busy) "测试中…" else "保存并测试") }
        }
        result?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("连接成功")) StatusOk else StatusWarn)
        }
        Spacer(Modifier.height(24.dp))
        Text("工作台 App 0.1 · 仅自己使用，访客请用公网链接", style = MaterialTheme.typography.bodySmall, color = TextMuted)
    }
}

private fun formatTime(ts: Double): String {
    if (ts <= 0) return "-"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date((ts * 1000).toLong()))
}
