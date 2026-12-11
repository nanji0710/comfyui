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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.CrashLog
import com.nanji.comfyworkbench.data.DeviceInfo
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.ParamSpec
import com.nanji.comfyworkbench.data.PromptItem
import com.nanji.comfyworkbench.data.RunInfo
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.Tailscale
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 本机自测用：临时把界面按「普通设备」渲染，验证管理页签与参数锁定；发版前置 false。 */
private const val GUEST_PREVIEW = false

private enum class Tab(val label: String, val icon: String) {
    Templates("生成", "🎨"),
    Gallery("图库", "🖼️"),
    Queue("队列", "📋"),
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
    var autoTailscale by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        runCatching { api.me() }
            .onSuccess { isAdmin = it.admin && !GUEST_PREVIEW }
            .onFailure {
                pairGate = true
                // 像是网络不通（不是 401）且装了 Tailscale：顺手把 Tailscale 拉起来
                if ((it as? ApiException)?.code != 401 && Tailscale.isInstalled(context)) {
                    autoTailscale = Tailscale.open(context)
                }
            }
    }

    if (pairGate) {
        PairingScreen(api, settings, autoTailscale) {
            pairGate = false
            scope.launch { runCatching { api.me() }.onSuccess { isAdmin = it.admin } }
        }
        return
    }

    BackHandler(enabled = detail != null) { detail = null }
    BackHandler(enabled = detail == null && showSettings) { showSettings = false }

    val pageBackdrop = rememberLayerBackdrop()
    val tabs = remember(isAdmin) {
        buildList { add(Tab.Templates); add(Tab.Gallery); add(Tab.Queue); if (isAdmin) add(Tab.Admin) }
    }
    val index = tabs.indexOf(tab).coerceAtLeast(0)

    Box(Modifier.fillMaxSize()) {
        // 被采样的一层：渐变底 + 页面内容。底栏必须画在它外面，否则会自己采自己。
        Column(
            Modifier
                .fillMaxSize()
                .layerBackdrop(pageBackdrop)
                .drawBehind { drawPageBackdrop() }
                .statusBarsPadding(),
        ) {
            Header(
                title = when {
                    detail != null -> detail!!.name
                    showSettings -> "设置"
                    tab == Tab.Templates -> "工作台"
                    tab == Tab.Gallery -> "图库"
                    tab == Tab.Queue -> "队列"
                    else -> "管理"
                },
                showBack = detail != null || showSettings,
                onBack = { if (detail != null) detail = null else showSettings = false },
            )
            // 内容区比屏幕底再收 26dp：落到玻璃底栏下沿以内，底栏下面不漏内容
            Box(Modifier.weight(1f).navigationBarsPadding().padding(bottom = 26.dp)) {
                when {
                    showSettings -> SettingsScreen(
                        api = api,
                        settings = settings,
                        initial = baseUrl,
                        onSave = { url -> baseUrl = url },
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
                    tab == Tab.Queue -> QueueScreen(api, onGoGenerate = { tab = Tab.Templates })
                    else -> AdminRoot(api, isAdmin, settings.baseUrl, onOpenSettings = { showSettings = true })
                }
            }
            // 内容故意滚到底栏下面，玻璃才有东西可折射；各列表自己留 128dp 底部内边距
        }

        ProvidePageBackdrop(pageBackdrop) {
            // 键盘弹出时收起底栏：否则它会被顶到键盘上面，挡住输入区
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            if (!imeVisible) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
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
private fun PairingScreen(
    api: WorkbenchApi,
    settings: Settings,
    autoTailscale: Boolean,
    onDone: () -> Unit,
) {
    var url by remember { mutableStateOf(settings.baseUrl) }
    var token by remember { mutableStateOf(settings.accessToken) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tailscaleInstalled = remember { Tailscale.isInstalled(context) }

    // Tailscale 连上后自动重连进入，不用手动点
    LaunchedEffect(Unit) {
        while (true) {
            delay(2500)
            val me = runCatching { api.me() }.getOrNull() ?: continue
            status = "已连上服务器，正在进入…"
            onDone()
            return@LaunchedEffect
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        listOf(Color(0xFFFAFDFB), Color(0xFFE9F6F0), Color(0xFFD7EFE4)),
                    )
                )
                val center = Offset(size.width * 0.18f, size.height * 0.82f)
                val radius = size.width
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x668FE3C8), Color(0x008FE3C8)),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(64.dp))
            Box(
                Modifier
                    .width(56.dp)
                    .height(56.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Color(0xFF8FE3C8), Color(0xFF2F917A)))),
                contentAlignment = Alignment.Center,
            ) {
                Text("工", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(16.dp))
            Text("连接工作台", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                "手机连上 Tailscale 后直接点「连接」即可；\n家里局域网需要填访问口令。",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            Spacer(Modifier.height(22.dp))
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("服务器地址") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("访问口令（Tailscale 可留空）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(18.dp))
            GlassButton(
                onClick = {
                    val normalized = url.trim().trimEnd('/').let {
                        if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
                    }
                    url = normalized
                    busy = true
                    status = null
                    settings.accessToken = token
                    settings.baseUrl = normalized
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
                            status = "连不上 $normalized：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                filled = true,
                contentPadding = PaddingValues(vertical = 14.dp),
            ) {
                Text(if (busy) "连接中…" else "配对 / 连接", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            status?.let {
                Spacer(Modifier.height(14.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = StatusWarn)
            }
            if (tailscaleInstalled) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassButton(onClick = { Tailscale.open(context) }) {
                        Text("打开 Tailscale", color = AccentLight, fontWeight = FontWeight.Medium)
                    }
                    Text(
                        if (autoTailscale) "已帮你拉起 Tailscale，连上后自动进入" else "连上后会自动进入，不用再点",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(
                "安卓不允许第三方 App 直接开关 VPN，所以只能一键跳到 Tailscale；连上后本页 2.5 秒轮询一次，会自动进来。",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "默认地址是家里电脑的 Tailscale 地址；手机没装/没连 Tailscale 时改成局域网地址（如 192.168.x.x:8189）。",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            Spacer(Modifier.height(40.dp))
        }
    }
}

/* ───────────────────────── 公共小组件 ───────────────────────── */

@Composable
private fun Header(title: String, showBack: Boolean, onBack: () -> Unit) {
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

/** 带鉴权头的图片：/api/image 和 JSON 接口一样要令牌/设备 cookie，Coil 默认请求带不上。 */
@Composable
private fun AuthedImage(
    api: WorkbenchApi,
    image: ImageRef,
    width: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val context = LocalContext.current
    val request = remember(image.filename, image.subfolder, image.type, width) {
        ImageRequest.Builder(context)
            .data(api.imageUrl(image, width))
            .apply {
                api.authHeaders().forEach { (key, value) -> addHeader(key, value) }
                crossfade(true)
            }
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier,
    )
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
    var remaining by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(0L) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        items = null
        failed = null
        checks = null
        try {
            val health = runCatching { api.health() }
                .fold({ if (it) "✅ 通" else "❌ 返回异常" }, { "❌ ${it.message}" })
            val me = runCatching { api.me() }
            me.onSuccess { remaining = it.remaining }
            val identity = me.fold({ if (it.admin) "✅ 管理员" else "✅ 普通设备" }, { "❌ ${it.message}" })
            val templates = runCatching { api.templates() }
            val count = templates.fold({ "✅ ${it.first.size} 个" }, { "❌ ${it.message}" })
            checks = listOf(
                "服务器" to serverLabel.removePrefix("http://").removePrefix("https://"),
                "健康检查" to health,
                "身份" to identity,
                "模板" to count,
            )
            templates.onSuccess { items = it.first }
                .onFailure { failed = it.message; items = emptyList() }
            updatedAt = System.currentTimeMillis()
        } finally {
            loading = false
        }
    }

    val list = items
    when {
        list == null -> Loading()
        list.isEmpty() -> Column(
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
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                StatusStrip(
                    server = serverLabel.removePrefix("http://").removePrefix("https://"),
                    isAdmin = isAdmin,
                    remaining = remaining,
                    count = list.size,
                    loading = loading,
                    updatedAt = updatedAt,
                    onRefresh = { if (!loading) reload += 1 },
                )
            }
            if (failed != null) item { DiagCard(checks) { reload += 1 } }
            items(list, key = { it.id }) { tpl ->
                WorkflowCard(tpl) { onOpen(tpl.id) }
            }
        }
    }
}

/** 顶部连接条：一个点 + 服务器 + 身份/额度 + 刷新。 */
@Composable
private fun StatusStrip(
    server: String,
    isAdmin: Boolean,
    remaining: Int?,
    count: Int,
    loading: Boolean,
    updatedAt: Long,
    onRefresh: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(8.dp).height(8.dp).clip(CircleShape).background(Color(0xFF45B08C)))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (loading) "正在刷新…" else "已连接 · $count 个工作流",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                buildString {
                    append(server)
                    append(" · ")
                    append(if (isAdmin) "管理员" else "普通设备")
                    remaining?.let { append(" · 剩 $it 张") }
                    if (updatedAt > 0) append(" · ${formatClock(updatedAt)} 刷新")
                },
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        RefreshChip(loading, onRefresh)
    }
}

/** 工作流卡：左侧渐变小方块 + 名称/参数 + 打开。 */
@Composable
private fun WorkflowCard(tpl: TemplateInfo, onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(44.dp)
                    .height(44.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(Brush.linearGradient(listOf(Color(0xFF9FF0D8), Color(0xFF4FB492)))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tpl.name.trim().take(1).ifBlank { "?" },
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    tpl.name,
                    style = MaterialTheme.typography.bodyLarge,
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
            Text("›", color = TextMuted, style = MaterialTheme.typography.titleMedium)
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
    var currentRunId by remember { mutableStateOf<String?>(null) }
    var batch by remember { mutableStateOf(1) }
    var pro by remember { mutableStateOf(false) }
    var library by remember { mutableStateOf<List<PromptItem>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(template.id) {
        runCatching { api.prompts() }.onSuccess { library = it }
    }

    LaunchedEffect(template.id) {
        template.params.forEach { spec ->
            values[spec.key] = when (spec.type) {
                "number" -> spec.default ?: 0
                "bool" -> spec.default ?: false
                "select" -> (spec.default as? String)?.takeIf { it.isNotBlank() }
                    ?: spec.options.firstOrNull().orEmpty()
                else -> spec.default ?: ""
            }
        }
    }

    fun isNegative(spec: ParamSpec): Boolean =
        spec.key.contains("negative", true) || spec.label.contains("负面") || spec.label.contains("反向")

    val prompts = template.params.filter { it.type == "text" && !isNegative(it) }
    val negatives = template.params.filter { it.type == "text" && isNegative(it) }
    val choices = template.params.filter { it.type == "select" }
    val extras = template.params.filter { it.type != "text" && it.type != "select" }

    Column(Modifier.fillMaxSize()) {
        val listState = rememberLazyListState()
        // 新任务出现时滚到底部的结果卡；只在 run id 变化时滚一次，避免和用户抢滚动
        LaunchedEffect(run?.id) {
            if (run != null) {
                runCatching {
                    listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(template.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${template.params.size} 个参数",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        GlassSegmented(
                            options = listOf("普通", "专业"),
                            selectedIndex = if (pro) 1 else 0,
                            onSelect = { pro = it == 1 },
                            modifier = Modifier.width(132.dp),
                        )
                    }
                }
            }

            if (prompts.isNotEmpty()) {
                item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text("提示词", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        Spacer(Modifier.height(6.dp))
                        prompts.forEachIndexed { index, spec ->
                            if (index > 0) Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = values[spec.key]?.toString().orEmpty(),
                                onValueChange = { values[spec.key] = it },
                                label = { Text(spec.label) },
                                placeholder = { Text("描述你想要的画面…") },
                                minLines = if (spec.multiline) 4 else 2,
                                maxLines = 8,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (prompts.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            val firstKey = prompts.first().key
                            val current = values[firstKey]?.toString().orEmpty()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "提示词库",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextMuted,
                                    modifier = Modifier.weight(1f),
                                )
                                if (current.isNotBlank()) {
                                    GlassChip("＋ 存起来", false) {
                                        scope.launch {
                                            runCatching {
                                                api.savePrompt(current, current.replace("\n", " ").take(12), template.name)
                                            }
                                            library = runCatching { api.prompts() }.getOrDefault(library)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            val mine = library.filter { it.template.isBlank() || it.template == template.name }
                            if (mine.isEmpty()) {
                                Text(
                                    "这个工作流还没有收藏的提示词（输了字点「存起来」）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextMuted,
                                )
                            } else {
                                var showAll by remember { mutableStateOf(false) }
                                ChipRow(
                                    options = mine.take(6).map { it.title },
                                    selected = null,
                                    onSelect = { title ->
                                        mine.firstOrNull { it.title == title }?.let { values[firstKey] = it.text }
                                    },
                                )
                                if (mine.size > 6) {
                                    Spacer(Modifier.height(8.dp))
                                    GlassChip("全部 ${mine.size} 条", false, onClick = { showAll = true })
                                }
                                if (showAll) {
                                    OptionSheet(
                                        title = "提示词库",
                                        options = mine.map { it.title },
                                        selected = null,
                                        onSelect = { title ->
                                            mine.firstOrNull { it.title == title }?.let { values[firstKey] = it.text }
                                        },
                                        onDismiss = { showAll = false },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (choices.isNotEmpty()) {
                item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        choices.forEachIndexed { index, spec ->
                            if (index > 0) Spacer(Modifier.height(14.dp))
                            ChoiceField(
                                spec = spec,
                                value = values[spec.key] as? String,
                                enabled = isAdmin,
                            ) { values[spec.key] = it }
                        }
                    }
                }
            }

            if (pro && extras.isNotEmpty()) {
                item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text("专业参数", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        Spacer(Modifier.height(10.dp))
                        extras.forEachIndexed { index, spec ->
                            if (index > 0) Spacer(Modifier.height(12.dp))
                            ParamField(api, context, spec, values[spec.key], isAdmin) { values[spec.key] = it }
                        }
                        if (negatives.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            negatives.forEach { spec ->
                                OutlinedTextField(
                                    value = values[spec.key]?.toString().orEmpty(),
                                    onValueChange = { values[spec.key] = it },
                                    label = { Text(spec.label) },
                                    minLines = 2,
                                    maxLines = 6,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                        }
                    }
                }
            } else if (extras.isNotEmpty() || negatives.isNotEmpty()) {
                item {
                    GlassCard(Modifier.fillMaxWidth(), onClick = { pro = true }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "还有 ${extras.size + negatives.size} 个专业参数",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                                modifier = Modifier.weight(1f),
                            )
                            Text("展开 ›", style = MaterialTheme.typography.bodySmall, color = AccentLight)
                        }
                    }
                }
            }

            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("一次生成几张", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 4, 8).forEach { option ->
                            GlassChip(option.toString(), batch == option, onClick = { batch = option })
                        }
                    }
                }
            }

            error?.let {
                item { Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall) }
            }

            run?.let { info ->
                item {
                    val images = info.items.flatMap { it.images }
                    GlassCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (info.status) {
                                    "done" -> "已完成"
                                    "error" -> "出错了"
                                    "cancelled" -> "已取消"
                                    else -> "排队/生成中…"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (busy) CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                        }
                        if (images.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                modifier = Modifier.fillMaxWidth().height(230.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                gridItems(images) { image ->
                                    AuthedImage(
                                        api = api,
                                        image = image,
                                        width = 400,
                                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium),
                                    )
                                }
                            }
                        }
                        info.items.firstOrNull { it.error != null }?.error?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, color = StatusDanger, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                        }
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp)
                .padding(bottom = 96.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (busy) {
                GlassChip("取消", false) {
                    scope.launch { runCatching { currentRunId?.let { api.cancel(it) } } }
                }
            }
            GlassButton(
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        run = null
                        scope.launch {
                            try {
                                val id = api.generate(template.id, values.toMap(), batch)
                                currentRunId = id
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
                modifier = Modifier.weight(1f),
                enabled = !busy,
                filled = true,
                contentPadding = PaddingValues(vertical = 14.dp),
            ) {
                Text(
                    if (busy) "生成中…" else if (batch > 1) "生成 $batch 张" else "生成",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** 下拉类参数：选项少的用胶囊，选项多的（K 采样器等）收成一行，点开底部面板选。 */
@Composable
private fun ChoiceField(
    spec: ParamSpec,
    value: String?,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    var sheet by remember { mutableStateOf(false) }
    val current = value.orEmpty().ifBlank { spec.options.firstOrNull().orEmpty() }

    if (!enabled) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                spec.label + " 🔒",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.weight(1f),
            )
            Text(current, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
        }
        return
    }

    // 选项少且字都不长（flow / euler 这种）才铺胶囊；模型文件名那种长选项一律收成一行
    val shortOptions = spec.options.size <= 4 && spec.options.sumOf { it.length } <= 26
    if (shortOptions) {
        Text(spec.label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
        Spacer(Modifier.height(6.dp))
        ChipRow(spec.options, current, onSelect = onChange)
        return
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(Color(0x8CF2F8F4))
            .clickable { sheet = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                spec.label,
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                current,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("${spec.options.size} 项", style = MaterialTheme.typography.labelSmall, color = TextMuted)
        Spacer(Modifier.width(6.dp))
        Text("›", color = TextMuted)
    }

    if (sheet) {
        OptionSheet(
            title = spec.label,
            options = spec.options,
            selected = current,
            onSelect = onChange,
            onDismiss = { sheet = false },
        )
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
                        AuthedImage(
                            api = api,
                            image = ImageRef(name, "", "input"),
                            width = 160,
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

private data class GalleryItem(val image: ImageRef, val run: GalleryRun)

private data class DayGroup(val day: String, val items: List<GalleryItem>)

@Composable
private fun GalleryScreen(api: WorkbenchApi) {
    var runs by remember { mutableStateOf<List<GalleryRun>?>(null) }
    var favorites by remember { mutableStateOf<Set<String>>(emptySet()) }
    var viewer by remember { mutableStateOf<GalleryItem?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(0L) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(reload) {
        loading = true
        try {
            runCatching { api.gallery() }.onSuccess { runs = it }
                .onFailure { if (runs == null) runs = emptyList() }
            runCatching { api.favorites() }.onSuccess { favorites = it }
            updatedAt = System.currentTimeMillis()
        } finally {
            loading = false
        }
    }

    val groups = remember(runs) {
        runs.orEmpty()
            .flatMap { run -> run.images.map { GalleryItem(it, run) } }
            .groupBy { dayLabel(it.run.createdAt) }
            .map { (day, items) -> DayGroup(day, items) }
    }
    val total = remember(runs) { runs.orEmpty().sumOf { it.images.size } }

    when {
        runs == null -> Loading()
        groups.isEmpty() -> Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("图库还是空的", color = TextMuted)
            Spacer(Modifier.height(6.dp))
            Text("生成成功的图会出现在这里", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            Spacer(Modifier.height(14.dp))
            RefreshChip(loading, onClick = { reload += 1 })
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 128.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-head") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        buildString {
                            append(if (loading) "刷新中…" else "共 $total 张")
                            if (updatedAt > 0 && !loading) append(" · ${formatClock(updatedAt)} 刷新")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    RefreshChip(loading, onClick = { reload += 1 })
                }
            }
            groups.forEach { group ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "day-${group.day}") {
                    Text(
                        group.day,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                itemsIndexed(group.items) { _, item ->
                    // 不传 key：用位置做 key，同一张图重复出现也不会撞 key 崩页面
                    AuthedImage(
                        api = api,
                        image = item.image,
                        width = 360,
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(MaterialTheme.shapes.small)
                            .clickable { toast = null; viewer = item },
                    )
                }
            }
        }
    }

    viewer?.let { item ->
        val image = item.image
        val run = item.run
        val key = favKey(image)
        var busy by remember(key) { mutableStateOf(false) }
        var note by remember(key) { mutableStateOf<String?>(null) }

        Dialog(onDismissRequest = { viewer = null }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFFFFFF), MaterialTheme.shapes.large)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                AuthedImage(
                    api = api,
                    image = image,
                    width = 1280,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().height(240.dp).clip(MaterialTheme.shapes.medium),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    run.templateName.ifBlank { "未命名工作流" } + " · " + formatTime(run.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )
                if (run.prompt.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(
                            run.prompt,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text("这张图没记录提示词", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
                if (run.negative.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "负面：${run.negative}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                val on = runCatching { api.toggleFavorite(image, key !in favorites) }.getOrDefault(false)
                                favorites = if (on) favorites + key else favorites - key
                                note = if (on) "已收藏" else "已取消收藏"
                            }
                        },
                    ) { Text(if (key in favorites) "♥ 已收藏" else "♡ 收藏") }
                    TextButton(
                        onClick = {
                            scope.launch {
                                try {
                                    val bytes = api.download(image)
                                    saveImageToGallery(context, bytes, image.filename)
                                    note = "已保存到相册"
                                } catch (e: Exception) {
                                    note = "保存失败：${e.message}"
                                }
                            }
                        },
                    ) { Text("保存到相册") }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    GlassButton(
                        onClick = {
                            if (!busy && run.templateId.isNotBlank()) {
                                busy = true
                                note = null
                                scope.launch {
                                    try {
                                        api.generate(run.templateId, run.params, 1)
                                        note = "已按这条提示词提交 1 张，去「队列」看进度"
                                    } catch (e: Exception) {
                                        note = "提交失败：${e.message}"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        },
                        enabled = !busy && run.templateId.isNotBlank(),
                        filled = true,
                    ) {
                        Text(
                            if (busy) "提交中…" else "按这条再来一张",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { viewer = null }) { Text("关闭") }
                }
                (note ?: toast)?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.contains("失败") || it.contains("连不上")) StatusDanger else StatusOk,
                    )
                }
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
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var crashText by remember { mutableStateOf(CrashLog.lastCrash(context)) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(16.dp),
    ) {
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
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassButton(
                onClick = {
                    val normalized = url.trim().trimEnd('/').let {
                        if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
                    }
                    url = normalized
                    busy = true
                    result = null
                    settings.accessToken = token
                    settings.baseUrl = normalized
                    onSave(normalized)
                    scope.launch {
                        val ok = runCatching { api.health() }.getOrDefault(false)
                        val me = runCatching { api.me() }.getOrNull()
                        result = if (ok && me != null) {
                            "连接成功" + if (me.admin) "（管理员设备）" else "（普通设备，需要电脑上批准）"
                        } else {
                            "连不上 $normalized：检查 Tailscale、口令或 ComfyUI 是否在运行"
                        }
                        busy = false
                    }
                },
                enabled = !busy,
                filled = true,
            ) { Text(if (busy) "测试中…" else "保存并测试", color = Color.White, fontWeight = FontWeight.SemiBold) }
            Text(
                "保存后按左上角 ← 回管理页",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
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

        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (Tailscale.isInstalled(context)) {
                GlassChip("打开 Tailscale", false) { Tailscale.open(context) }
            }
            GlassChip("清空崩溃日志", false) {
                CrashLog.clear(context)
                crashText = null
            }
        }
        crashText?.let { log ->
            Spacer(Modifier.height(14.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Text("上次崩溃（把这段发给我就能定位）", style = MaterialTheme.typography.bodySmall, color = StatusDanger)
                Spacer(Modifier.height(6.dp))
                Text(
                    log.lineSequence().take(8).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                GlassChip("复制日志", false) { clipboard.setText(AnnotatedString(log)) }
            }
        }
    }
}

internal fun formatTime(ts: Double): String {
    if (ts <= 0) return "-"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date((ts * 1000).toLong()))
}

/** 「刚刚刷新」用的时分，比如 23:26。 */
internal fun formatClock(ms: Long): String =
    if (ms <= 0) "" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

private fun dayLabel(ts: Double): String {
    if (ts <= 0) return "未知日期"
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date((ts * 1000).toLong()))
}

private fun favKey(image: ImageRef): String =
    "${image.type.ifBlank { "output" }}/${image.subfolder}/${image.filename}"
