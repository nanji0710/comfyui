package com.nanji.comfyworkbench.ui

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.DeviceInfo
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.ImageRef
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
    var pairGate by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        runCatching { api.me() }
            .onSuccess { isAdmin = it.admin }
            .onFailure { pairGate = true }
    }

    if (pairGate) {
        PairingScreen(api, settings) {
            pairGate = false
            scope.launch { runCatching { api.me() }.onSuccess { isAdmin = it.admin } }
        }
        return
    }

    BackHandler(enabled = detail != null) { detail = null }
    BackHandler(enabled = detail == null && showSettings) { showSettings = false }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            val tabs = remember(isAdmin) {
                buildList { add(Tab.Templates); add(Tab.Gallery); if (isAdmin) add(Tab.Admin) }
            }
            val index = tabs.indexOf(tab).coerceAtLeast(0)
            Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
                GlassBottomBar(
                    items = tabs.map { it.icon to it.label },
                    selectedIndex = if (detail == null && !showSettings) index else -1,
                    onSelect = { i ->
                        tab = tabs[i]
                        detail = null
                        showSettings = false
                    },
                )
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
                        settings = settings,
                        initial = baseUrl,
                        onSave = { url -> baseUrl = url; showSettings = false },
                    )
                    detail != null -> TemplateFormScreen(api, detail!!, isAdmin)
                    tab == Tab.Templates -> TemplatesScreen(api, settings.baseUrl, isAdmin, onOpen = { id ->
                        scope.launch {
                            runCatching { api.template(id) }
                                .onSuccess { detail = it }
                                .onFailure { error = it.message }
                        }
                    })
                    tab == Tab.Gallery -> GalleryScreen(api)
                    else -> AdminRoot(api, isAdmin)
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

/* ───────────────────────── 配对（局域网/首次） ───────────────────────── */

@Composable
private fun PairingScreen(api: WorkbenchApi, settings: Settings, onDone: () -> Unit) {
    var token by remember { mutableStateOf(settings.accessToken) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("连接工作台", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            "手机连上 Tailscale 后直接点「配对」即可；\n家里局域网需要填访问口令。",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
        )
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("访问口令（Tailscale 可留空）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                busy = true
                status = null
                settings.accessToken = token
                scope.launch {
                    try {
                        var state = api.pair(token.ifBlank { null })
                        while (true) {
                            when {
                                state.approved -> {
                                    status = "已授权，正在进入…"
                                    onDone()
                                    return@launch
                                }
                                state.blocked != null -> {
                                    status = state.blocked
                                    return@launch
                                }
                                state.needToken -> {
                                    status = "需要邀请令牌：请到管理页建一个，或在 Tailscale 下使用"
                                    return@launch
                                }
                                else -> status = "已发送配对请求，请在电脑上点「允许」…"
                            }
                            delay(2000)
                            state = api.pair()
                        }
                    } catch (e: ApiException) {
                        status = if (e.code == 401) "口令不对，或需要先在管理页设置访问口令" else e.message
                    } catch (e: Exception) {
                        status = e.message
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = !busy,
        ) {
            Text(if (busy) "连接中…" else "配对 / 连接", fontWeight = FontWeight.SemiBold)
        }
        status?.let {
            Spacer(Modifier.height(14.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = StatusWarn)
        }
        Spacer(Modifier.height(24.dp))
        TextButton(onClick = { /* 设置入口在主页，这里只提示 */ }) {
            Text("地址：${settings.baseUrl}", color = TextMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/* ───────────────────────── 公共小组件 ───────────────────────── */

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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = if (showBack) 0.dp else 4.dp),
        )
        TextButton(onClick = onSettings) { Text("设置", color = TextMuted) }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        colors = CardDefaults.cardColors(containerColor = Color(0xF7FFFFFF), contentColor = MaterialTheme.colorScheme.onSurface),
        border = BorderStroke(1.dp, Color(0x2E407A62)),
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
private fun DiagCard(checks: List<Pair<String, String>>?, onRetry: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("连接", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            GlassChip("重新检查", false, onClick = onRetry)
        }
        Spacer(Modifier.height(6.dp))
        if (checks == null) {
            Text("检查中…", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        } else {
            checks.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(label, color = TextMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(72.dp))
                    Text(
                        value,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (value.startsWith("❌")) StatusDanger else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun TemplatesScreen(api: WorkbenchApi, serverLabel: String, isAdmin: Boolean, onOpen: (String) -> Unit) {
    var items by remember { mutableStateOf<List<TemplateInfo>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var checks by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        items = null
        failed = null
        checks = null
        val health = runCatching { api.health() }
            .fold({ if (it) "✅ 通" else "❌ 返回异常" }, { "❌ ${it.message}" })
        val me = runCatching { api.me() }
            .fold({ if (it.admin) "✅ 管理员" else "✅ 普通设备" }, { "❌ ${it.message}" })
        val templates = runCatching { api.templates() }
        val count = templates.fold({ "✅ ${it.first.size} 个" }, { "❌ ${it.message}" })
        checks = listOf(
            "服务器" to serverLabel.removePrefix("http://").removePrefix("https://"),
            "健康检查" to health,
            "身份" to me,
            "模板" to count,
        )
        templates.onSuccess { items = it.first }
            .onFailure { failed = it.message; items = emptyList() }
    }

    when {
        items == null -> Loading()
        items!!.isEmpty() -> Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DiagCard(checks) { reload += 1 }
            Text(
                failed ?: "还没有模板：先在电脑上「发布到工作台」",
                color = TextMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        else -> LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { DiagCard(checks) { reload += 1 } }
            items(items!!, key = { it.id }) { tpl ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tpl.name, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${tpl.paramCount} 个参数 · ${formatTime(tpl.updatedAt)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        GlassButton(onClick = { onOpen(tpl.id) }) { Text("打开") }
                    }
                }
            }
        }
    }
}

/* ───────────────────────── 模板表单 + 生成 ───────────────────────── */

@Composable
private fun TemplateFormScreen(api: WorkbenchApi, template: TemplateDetail, isAdmin: Boolean) {
    val values = remember(template.id) { mutableStateMapOf<String, Any?>() }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableStateOf<RunInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var batch by remember { mutableStateOf(1) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(template.id) {
        template.params.forEach { spec ->
            values[spec.key] = when (spec.type) {
                "number" -> spec.default ?: 0
                "bool" -> spec.default ?: false
                else -> spec.default ?: ""
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(template.params, key = { it.key }) { spec ->
                ParamField(api, context, spec, values[spec.key], isAdmin) { values[spec.key] = it }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 4, 8).forEach { option ->
                GlassChip(option.toString(), batch == option, onClick = { batch = option })
            }
            Spacer(Modifier.weight(1f))
            GlassButton(
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        run = null
                        scope.launch {
                            try {
                                val id = api.generate(template.id, values.toMap(), batch)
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
                    }
                },
                enabled = !busy,
                filled = true,
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
            ) {
                Text(if (busy) "生成中…" else "生成", fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall)
        }

        run?.let { info ->
            Spacer(Modifier.height(10.dp))
            Text(
                when (info.status) {
                    "done" -> "已完成"
                    "error" -> "出错了"
                    "cancelled" -> "已取消"
                    else -> "排队/生成中…"
                },
                style = MaterialTheme.typography.titleSmall,
            )
            val images = info.items.flatMap { it.images }
            if (images.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().height(220.dp),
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

@Composable
private fun ParamField(
    api: WorkbenchApi,
    context: android.content.Context,
    spec: ParamSpec,
    value: Any?,
    isAdmin: Boolean,
    onChange: (Any?) -> Unit,
) {
    when (spec.type) {
        "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.label + if (isAdmin) "" else " 🔒", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = value == true, enabled = isAdmin, onCheckedChange = { onChange(it) })
        }

        "select" -> {
            var sheet by remember { mutableStateOf(false) }
            Column {
                Text(spec.label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Spacer(Modifier.height(6.dp))
                if (spec.options.size <= 8) {
                    ChipRow(spec.options, value as? String, onSelect = { onChange(it) })
                } else {
                    GlassButton(onClick = { sheet = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            (value as? String).orEmpty().ifBlank { "选择…" },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                    }
                    if (sheet) {
                        OptionSheet(
                            title = spec.label,
                            options = spec.options,
                            selected = value as? String,
                            onSelect = { onChange(it) },
                            onDismiss = { sheet = false },
                        )
                    }
                }
            }
        }

        "number" -> OutlinedTextField(
            enabled = isAdmin,
            value = value?.toString().orEmpty(),
            onValueChange = { text ->
                onChange(if (spec.integer) text.filter { it.isDigit() || it == '-' } else text.filter { it.isDigit() || it == '-' || it == '.' })
            },
            label = { Text(spec.label) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        "image" -> {
            var name by remember { mutableStateOf((value as? String).orEmpty()) }
            var uploading by remember { mutableStateOf(false) }
            var uploadError by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()
            val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                uploading = true
                uploadError = null
                scope.launch {
                    try {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("读取图片失败")
                        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                        val ext = when {
                            mime.contains("png") -> "png"
                            mime.contains("webp") -> "webp"
                            else -> "jpg"
                        }
                        val uploaded = api.uploadImage(bytes, "wb_${System.currentTimeMillis()}.$ext", mime)
                        name = uploaded
                        onChange(uploaded)
                    } catch (e: Exception) {
                        uploadError = e.message
                    } finally {
                        uploading = false
                    }
                }
            }
            Column {
                Text(spec.label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (name.isNotBlank()) {
                        AsyncImage(
                            model = api.imageUrl(ImageRef(name, "", "input"), 160),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.width(56.dp).height(56.dp).clip(MaterialTheme.shapes.small),
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        enabled = !uploading,
                    ) {
                        Text(if (uploading) "上传中…" else if (name.isBlank()) "选择图片" else "换一张")
                    }
                    if (name.isNotBlank()) {
                        Text(name, style = MaterialTheme.typography.bodySmall, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                uploadError?.let { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) }
            }
        }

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

private data class DayGroup(val day: String, val images: List<ImageRef>)

@Composable
private fun GalleryScreen(api: WorkbenchApi) {
    var runs by remember { mutableStateOf<List<GalleryRun>?>(null) }
    var favorites by remember { mutableStateOf<Set<String>>(emptySet()) }
    var viewer by remember { mutableStateOf<ImageRef?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        runCatching { api.gallery() }.onSuccess { runs = it }.onFailure { runs = emptyList() }
        runCatching { api.favorites() }.onSuccess { favorites = it }
    }

    val groups = remember(runs) {
        runs.orEmpty()
            .flatMap { run -> run.images.map { it to run.createdAt } }
            .groupBy { dayLabel(it.second) }
            .map { (day, pairs) -> DayGroup(day, pairs.map { it.first }) }
    }

    when {
        runs == null -> Loading()
        groups.isEmpty() -> EmptyState("图库还是空的", "生成成功的图会出现在这里")
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            groups.forEach { group ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "day-${group.day}") {
                    Text(
                        group.day,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                gridItems(group.images, key = { favKey(it) }) { image ->
                    AsyncImage(
                        model = api.imageUrl(image, 360),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(MaterialTheme.shapes.small)
                            .clickable { viewer = image },
                    )
                }
            }
        }
    }

    viewer?.let { image ->
        val key = favKey(image)
        Dialog(onDismissRequest = { viewer = null }) {
            Column(
                Modifier.fillMaxWidth().background(Color(0xFFFFFFFF), MaterialTheme.shapes.large).padding(10.dp),
            ) {
                AsyncImage(
                    model = api.imageUrl(image, 1280),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                val on = runCatching { api.toggleFavorite(image, key !in favorites) }.getOrDefault(false)
                                favorites = if (on) favorites + key else favorites - key
                                toast = if (on) "已收藏" else "已取消收藏"
                            }
                        },
                    ) { Text(if (key in favorites) "♥ 已收藏" else "♡ 收藏") }
                    TextButton(
                        onClick = {
                            scope.launch {
                                try {
                                    val bytes = api.download(image)
                                    saveImageToGallery(context, bytes, image.filename)
                                    toast = "已保存到相册"
                                } catch (e: Exception) {
                                    toast = "保存失败：${e.message}"
                                }
                            }
                        },
                    ) { Text("保存到相册") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { viewer = null }) { Text("关闭") }
                }
                toast?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TextMuted) }
            }
        }
    }
}

private fun saveImageToGallery(context: android.content.Context, bytes: ByteArray, name: String) {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ComfyWorkbench")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IllegalStateException("无法写入相册")
    resolver.openOutputStream(uri)?.use { it.write(bytes) }
    values.clear()
    values.put(MediaStore.Images.Media.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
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
        item { Text("设备授权", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp)) }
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
        item { Text("批准/撤销、令牌、公网、备份在 P3 接入", color = TextMuted, style = MaterialTheme.typography.bodySmall) }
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
    settings: Settings,
    initial: String,
    onSave: (String) -> Unit,
) {
    var url by remember { mutableStateOf(initial) }
    var token by remember { mutableStateOf(settings.accessToken) }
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
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("访问口令（仅局域网需要）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    busy = true
                    result = null
                    settings.accessToken = token
                    onSave(url.trim())
                    scope.launch {
                        val ok = runCatching { api.health() }.getOrDefault(false)
                        val me = runCatching { api.me() }.getOrNull()
                        result = if (ok && me != null) {
                            "连接成功" + if (me.admin) "（管理员设备）" else "（普通设备，可在管理页批准）"
                        } else {
                            "连不上：检查 Tailscale、口令或 ComfyUI 是否在运行"
                        }
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text(if (busy) "测试中…" else "保存并测试") }
        }
        result?.let {
            Spacer(Modifier.height(12.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (it.startsWith("连接成功")) StatusOk else StatusWarn,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text("工作台 App ${com.nanji.comfyworkbench.BuildConfig.VERSION_NAME} · 仅自己使用，访客请用公网链接", style = MaterialTheme.typography.bodySmall, color = TextMuted)
    }
}

private fun formatTime(ts: Double): String {
    if (ts <= 0) return "-"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date((ts * 1000).toLong()))
}

private fun dayLabel(ts: Double): String {
    if (ts <= 0) return "未知日期"
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date((ts * 1000).toLong()))
}

private fun favKey(image: ImageRef): String =
    "${image.type.ifBlank { "output" }}/${image.subfolder}/${image.filename}"
