package com.nanji.comfyworkbench.ui

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import org.json.JSONObject
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.CrashLog
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.Notifications
import com.nanji.comfyworkbench.data.ParamSpec
import com.nanji.comfyworkbench.data.PromptItem
import com.nanji.comfyworkbench.data.RunInfo
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.Tailscale
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.prepareImageForUpload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 本机自测用：临时把界面按「普通设备」渲染，验证管理页签与参数锁定；发版前置 false。 */
private const val GUEST_PREVIEW = false

/** 列表底部留白：保证最后一项能完整滑出来，并且停在底栏上方、不被遮住。 */
private const val LIST_BOTTOM_PAD = 28

/** 单个生成任务最多轮询 30 分钟；和 WorkbenchStore 里的恢复记录共用这个上限。 */
private const val MAX_POLL_MS = 30 * 60_000L

/**
 * 图库 / 队列的分页：
 * 后端上限分别是 200 和 100，一次取满（少一次往返），本地每页 60 / 30 条，点「加载更多」只加本地可见数量。
 */
private const val GALLERY_FETCH_LIMIT = 200
private const val GALLERY_PAGE = 60
internal const val QUEUE_FETCH_LIMIT = 100

private enum class Tab(val label: String, val icon: GlassIcon) {
    Templates("生成", GlassIcon.Sparkles),
    Gallery("图库", GlassIcon.Image),
    Queue("队列", GlassIcon.List),
    Admin("管理", GlassIcon.Gear),
}

@Composable
fun AppRoot(api: WorkbenchApi, settings: Settings) {
    var tab by remember { mutableStateOf(Tab.Templates) }
    var isAdmin by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<TemplateDetail?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(settings.baseUrl) }
    var error by remember { mutableStateOf<String?>(null) }
    // 每次打开 App 都先停在登录页（账号密码会预填），点登录才进工作台
    var pairGate by remember { mutableStateOf(true) }
    var autoTailscale by remember { mutableStateOf(false) }
    var booting by remember { mutableStateOf<String?>(null) }
    var routeBase by remember { mutableStateOf(Endpoints.activeBase(settings)) }
    // 局域网为什么没走成：待批准 / 口令不对（不静默回退，给一句可操作的话）
    var lanHint by remember { mutableStateOf<String?>(lanHintNow()) }
    // 当前是不是走公网兜底（手动切换按钮显示用）
    var routeFallback by remember { mutableStateOf(Endpoints.activeIsFallback) }
    var routeLabel by remember { mutableStateOf(Endpoints.activeLabel(settings)) }
    var showRouteMenu by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 顶部显示的「单程 XX ms」：登录后每 15 秒测一次
    var liveLatency by remember { mutableStateOf(-1L) }
    // 顶部胶囊：在 Tailscale / 公网兜底之间手动切换（普通账号也能用，不依赖管理页）
    fun applyRoute(mode: String) {
        settings.routeMode = mode
        scope.launch {
            Endpoints.fallback()
            Endpoints.resolve(context, settings)
            routeBase = Endpoints.activeBase(settings)
            routeFallback = Endpoints.activeIsFallback
            routeLabel = Endpoints.activeLabel(settings)
            lanHint = lanHintNow()
        }
    }

    LaunchedEffect(pairGate) {
        if (pairGate) return@LaunchedEffect
        while (true) {
            val started = System.currentTimeMillis()
            val ok = runCatching { api.me() }.isSuccess
            liveLatency = if (ok) System.currentTimeMillis() - started else -1
            routeFallback = Endpoints.activeIsFallback
            routeLabel = Endpoints.activeLabel(settings)
            delay(15000)
        }
    }

    LaunchedEffect(Unit) {
        // 先用进程内缓存点亮界面（切页签/重进 App 都不再白屏转圈），再决定要不要刷
        WorkbenchStore.me?.let { isAdmin = it.admin && !GUEST_PREVIEW }
        // 选线路：同一 Wi-Fi 走局域网（几毫秒），否则走 Tailscale 固定 IP
        runCatching { Endpoints.resolve(context, settings) }
        routeBase = Endpoints.activeBase(settings)
        lanHint = lanHintNow()
        routeFallback = Endpoints.activeIsFallback
        // 只有「实际走的线路」还是 Tailscale 固定地址时才需要拉起 VPN；
        // 已经切到局域网时不要打开 Tailscale（否则同一 Wi-Fi 下也会被拽进 VPN）。
        if (Tailscale.isTailscaleAddress(routeBase) && !Tailscale.isVpnActive(context)) {
            booting = "正在唤起 Tailscale…"
            autoTailscale = Tailscale.isInstalled(context) && Tailscale.open(context)
            if (!autoTailscale) booting = null
        }
        // 后台预热：模板 / 图库 / 队列首屏，和 me() 并发跑，用户点过去时就已经有数据了
        scope.launch {
            runCatching { api.templates() }.onSuccess { (list, admin) ->
                WorkbenchStore.saveTemplates(list, admin)
            }
        }
        scope.launch {
            runCatching { api.gallery(GALLERY_FETCH_LIMIT) }.onSuccess { WorkbenchStore.saveGallery(it, null) }
        }
        scope.launch {
            runCatching { api.runs(QUEUE_FETCH_LIMIT) }.onSuccess { WorkbenchStore.saveQueue(it) }
        }

        if (!WorkbenchStore.isStale(WorkbenchStore.meAt, WorkbenchStore.TTL_ME)) {
            booting = null
        } else {
            runCatching { api.me() }
                .onSuccess {
                    WorkbenchStore.saveMe(it)
                    isAdmin = it.admin && !GUEST_PREVIEW
                    booting = null
                }
                .onFailure {
                    pairGate = true
                    // 像是网络不通（不是 401）且当前线路是 Tailscale、也装了 Tailscale：顺手拉起来
                    val route = Endpoints.activeBase(settings)
                    if (!autoTailscale && (it as? ApiException)?.code != 401 &&
                        Tailscale.isTailscaleAddress(route) && Tailscale.isInstalled(context)
                    ) {
                        autoTailscale = Tailscale.open(context)
                    }
                }
        }
    }

    if (showRouteMenu) {
        RouteMenuDialog(
            currentLabel = routeLabel,
            currentBase = Endpoints.activeBase(settings),
            forcedPublic = settings.routeMode == "fallback",
            onAuto = {
                showRouteMenu = false
                applyRoute("auto")
            },
            onPublic = {
                showRouteMenu = false
                applyRoute("fallback")
            },
            onDismiss = { showRouteMenu = false },
        )
    }

    if (pairGate) {
        LoginScreen(api, settings, booting) {
            pairGate = false
            booting = null
            WorkbenchStore.clear()
            scope.launch {
                Endpoints.fallback()
                Endpoints.resolve(context, settings)
                runCatching { api.me() }.onSuccess {
                    WorkbenchStore.saveMe(it)
                    isAdmin = it.admin && !GUEST_PREVIEW
                }
            }
        }
        return
    }

    // 回到前台时重新判断一次线路（比如从外面回到家、连上 Wi-Fi），20 秒内不重复探测
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                System.currentTimeMillis() - Endpoints.lastResolvedAt > 20_000
            ) {
                scope.launch {
                    runCatching { Endpoints.resolve(context, settings) }
                    routeBase = Endpoints.activeBase(settings)
                    lanHint = lanHintNow()
                    routeFallback = Endpoints.activeIsFallback
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = detail != null) { detail = null }
    BackHandler(enabled = detail == null && showSettings) { showSettings = false }

    // 页面内容层：渐变底 + 页面内容
    val tabs = remember(isAdmin) {
        buildList { add(Tab.Templates); add(Tab.Gallery); add(Tab.Queue); if (isAdmin) add(Tab.Admin) }
    }
    // 被管理员降权（或换了非管理员线路）时 Admin 页签会消失，
    // 但 tab 状态还停在 Admin 会走到一个 `if (!isAdmin) return` 的页面 → 白屏。
    // 这里主动回落；下面的渲染分支再兜一层，避免首帧闪烁。
    LaunchedEffect(isAdmin) {
        if (tab == Tab.Admin && !isAdmin) tab = Tab.Templates
    }
    val index = tabs.indexOf(tab).coerceAtLeast(0)

    val openTemplate: (String) -> Unit = { id ->
        // 详情有缓存就直接进，不再等网络；没有才请求
        val cached = WorkbenchStore.detail(id)
        if (cached != null) {
            detail = cached
        } else {
            scope.launch {
                runCatching { api.template(id) }
                    .onSuccess {
                        WorkbenchStore.saveDetail(it)
                        detail = it
                    }
                    .onFailure { error = it.message }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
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
                trailing = {
                    if (detail == null && !showSettings) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GlassChip(
                                label = routeLabel,
                                selected = routeFallback,
                                onClick = { showRouteMenu = true },
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (liveLatency >= 0) "${liveLatency}ms" else "--",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (liveLatency >= 800) GlassColors.Warn else GlassColors.InkFaint,
                            )
                            Spacer(Modifier.width(4.dp))
                            GlassIconButton(
                                icon = GlassIcon.Gear,
                                onClick = { showSettings = true },
                                contentDescription = "设置（账号 / 线路 / 退出登录）",
                            )
                        }
                    }
                },
            )
            // 内容到玻璃底栏上方为止（底栏 64dp + 上下留白 20dp + 8dp 间隔 = 92dp）：
            // 内容不会钻到底栏下面，从根上杜绝“内容从玻璃里透出来”；各列表自己再留 128dp 底部内边距
            Box(
                Modifier
                    .weight(1f)
                    .navigationBarsPadding()
                    .padding(bottom = 92.dp)
                    .fadeOutBottom(56.dp),
            ) {
                when {
                    showSettings -> SettingsScreen(
                        api = api,
                        settings = settings,
                        initial = baseUrl,
                        isAdmin = isAdmin,
                        onSave = { url ->
                            // 注意：SettingsScreen 会先把新地址写进 settings.baseUrl，再回调这里，
                            // 所以不能拿 settings.baseUrl 比较（那样永远是 false，换服务器不清缓存）。
                            // 用 AppRoot 自己记住的旧地址 baseUrl 比较。
                            val changed = url != baseUrl
                            baseUrl = url
                            if (changed) {
                                WorkbenchStore.clear()
                                WorkbenchStore.setServer(url)
                                Endpoints.fallback()
                            }
                        },
                        onLogout = {
                            settings.forgetAccount(settings.savedUsername)
                            settings.sessionToken = ""
                            settings.savedPassword = ""
                            WorkbenchStore.clear()
                            showSettings = false
                            pairGate = true
                        },
                        onAddAccount = {
                            // 去登录另一个账号，但保留已登录账号列表，方便之后快捷切回
                            settings.savedPassword = ""
                            showSettings = false
                            pairGate = true
                        },
                        onSwitchAccount = { name ->
                            val token = settings.tokenFor(name)
                            showSettings = false
                            if (token.isNullOrBlank()) {
                                settings.savedUsername = name
                                settings.savedPassword = ""
                                settings.sessionToken = ""
                                WorkbenchStore.clear()
                                pairGate = true
                            } else {
                                settings.sessionToken = token
                                settings.savedUsername = name
                                settings.savedPassword = ""
                                WorkbenchStore.clear()
                                scope.launch {
                                    val ok = runCatching { api.me() }
                                        .onSuccess {
                                            WorkbenchStore.saveMe(it)
                                            isAdmin = it.admin
                                        }
                                        .isSuccess
                                    if (!ok) {
                                        // 会话过期：从列表里清掉，回登录页
                                        settings.forgetAccount(name)
                                        settings.sessionToken = ""
                                        pairGate = true
                                    }
                                    routeBase = Endpoints.activeBase(settings)
                                }
                            }
                        },
                    )
                    detail != null -> TemplateFormScreen(api, detail!!, isAdmin)
                    tab == Tab.Gallery -> GalleryScreen(api)
                    tab == Tab.Queue -> QueueScreen(api, onGoGenerate = { tab = Tab.Templates })
                    // isAdmin 变 false 时 Admin 页签已从 tabs 移除，这里也必须显式判断，
                    // 否则会落到 AdminRoot（首行 if (!isAdmin) return）→ 整页空白。
                    tab == Tab.Admin && isAdmin ->
                        AdminRoot(api, isAdmin, settings.baseUrl, onOpenSettings = { showSettings = true })
                    else -> TemplatesScreen(
                        api = api,
                        serverLabel = routeBase,
                        isAdmin = isAdmin,
                        lanHint = lanHint,
                        onOpen = openTemplate,
                        onNeedPair = { pairGate = true },
                    )
                }
                booting?.let { hint ->
                    Box(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        GlassChip(hint, false, onClick = {})
                    }
                }
            }
            // 内容止于底栏上方，玻璃后面只有页面渐变 + 极光
        }

        // 键盘弹出时收起底栏：否则它会被顶到键盘上面，挡住输入区。
        // ime 高度只在 layout 阶段读（hideWhenImeVisible），不在 composition 里读：
        // 否则键盘动画每一帧都会让整棵树重组。
        val imeInsets = WindowInsets.ime
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .hideWhenImeVisible(imeInsets)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            GlassBottomBar(
                items = tabs.map { GlassTab(it.icon, it.label) },
                selectedIndex = if (detail == null && !showSettings) index else -1,
                onSelect = { i ->
                    tab = tabs[i]
                    detail = null
                    showSettings = false
                },
            )
        }
    }

    error?.let { message ->
        GlassDialog(
            title = "出错了",
            message = message,
            confirmLabel = "知道了",
            dismissLabel = "关闭",
            onConfirm = { error = null },
            onDismiss = { error = null },
        )
    }
}

/**
 * 键盘可见时把自身高度压成 0（底栏收起）。
 *
 * 关键点：`insets.getBottom(this)` 在 **layout** 阶段读取，而不是在 composition 里读。
 * WindowInsets 是 snapshot state，键盘弹出/收起的动画每一帧都会变；在 composition 里读
 * 会让 AppRoot 整棵树每帧重组。放在 layout lambda 里只会触发这一小块的重新测量。
 */
private fun Modifier.hideWhenImeVisible(insets: WindowInsets): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (insets.getBottom(this) > 0) {
        layout(placeable.width, 0) {}
    } else {
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}

/* ───────────────────────── 配对（局域网/首次） ───────────────────────── */

@Composable
private fun LoginScreen(
    api: WorkbenchApi,
    settings: Settings,
    initialStatus: String?,
    onDone: () -> Unit,
) {
    var url by remember { mutableStateOf(settings.baseUrl) }
    var lanUrl by remember { mutableStateOf(settings.lanUrl) }
    var fallback by remember { mutableStateOf(settings.fallbackUrl) }
    var username by remember { mutableStateOf(settings.savedUsername) }
    var password by remember { mutableStateOf(settings.savedPassword) }
    var status by remember { mutableStateOf(initialStatus) }
    var busy by remember { mutableStateOf(false) }
    var vpnOn by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tailscaleInstalled = remember { Tailscale.isInstalled(context) }

    // 停在登录页时每 2 秒看一眼 VPN 状态：连上后按钮就变成「Tailscale 已连接」
    LaunchedEffect(Unit) {
        while (true) {
            vpnOn = Tailscale.isVpnActive(context)
            delay(2000)
        }
    }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
    }

    fun submit() {
        if (busy) return
        if (username.isBlank() || password.isBlank()) {
            status = "先填用户名和密码"
            return
        }
        busy = true
        status = "正在登录…"
        scope.launch {
            try {
                settings.baseUrl = normalizeUrl(url)
                settings.lanUrl = normalizeUrl(lanUrl)
                settings.fallbackUrl = normalizeUrl(fallback)
                // 依次试：主地址（Tailscale）→ 局域网 → 公网兜底。
                // 同一 Wi-Fi 下 Tailscale 没连时，直接就能用局域网进去。
                val candidates = listOf(settings.baseUrl, settings.lanUrl, settings.fallbackUrl)
                    .filter { it.isNotBlank() }
                    .distinct()
                var lastError: Exception? = null
                var account: JSONObject? = null
                for (base in candidates) {
                    try {
                        Endpoints.forceBase(base, settings)
                        account = api.login(username.trim(), password)
                        break
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
                if (account == null) {
                    status = (lastError?.message ?: "登录失败") +
                        "\n试过：" + candidates.joinToString("、") { it.removePrefix("http://").removePrefix("https://") }
                    return@launch
                }
                // 记住这次登录用的账号密码，下次打开直接预填；同时记进「已登录账号」列表
                settings.savedUsername = username.trim()
                settings.savedPassword = password
                settings.rememberAccount(
                    username.trim(),
                    settings.sessionToken,
                    account.optString("role") ?: "user",
                )
                WorkbenchStore.clear()
                // 登录成功后再选一次线路：这时有账号，能通过 /api/info 发现局域网地址
                Endpoints.fallback()
                Endpoints.resolve(context, settings)
                status = null
                onDone()
            } catch (e: Exception) {
                status = e.message ?: "登录失败"
            } finally {
                busy = false
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawPageBackdrop() },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(64.dp))
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(GlassColors.MintLight, GlassColors.MintDeep))),
                contentAlignment = Alignment.Center,
            ) {
                GlassIconView(GlassIcon.Sparkles, Modifier.size(26.dp), tint = Color.White)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "登录工作台",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "用管理员给你开的账号登录；能看到哪些工作流、哪些图，都由账号决定。",
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
            )
            Spacer(Modifier.height(22.dp))
            GlassTextField(
                value = url,
                onValueChange = { url = it },
                label = "服务器地址",
                placeholder = Settings.DEFAULT_BASE,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Spacer(Modifier.height(10.dp))
            GlassTextField(
                value = lanUrl,
                onValueChange = { lanUrl = it },
                label = "局域网地址（同一 Wi-Fi 时更快，可留空）",
                placeholder = "http://192.168.x.x:8189",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Spacer(Modifier.height(12.dp))
            GlassTextField(
                value = username,
                onValueChange = { username = it },
                label = "用户名",
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            GlassTextField(
                value = password,
                onValueChange = { password = it },
                label = "密码",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
            )
            Spacer(Modifier.height(10.dp))
            GlassTextField(
                value = fallback,
                onValueChange = { fallback = it },
                label = "备用地址（连不上时兜底，可留空）",
                placeholder = Settings.DEFAULT_FALLBACK,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Spacer(Modifier.height(18.dp))
            GlassButton(onClick = { submit() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                if (busy) {
                    CircularProgressIndicator(
                        Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = GlassColors.Ink,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    if (busy) "登录中…" else "登录",
                    color = GlassColors.Ink,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            if (tailscaleInstalled) {
                Spacer(Modifier.height(10.dp))
                GlassButton(
                    onClick = { if (!vpnOn) Tailscale.open(context) },
                    enabled = !vpnOn,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (vpnOn) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(GlassColors.MintDeep),
                        )
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        if (vpnOn) "Tailscale 已连接" else "打开 Tailscale",
                        color = if (vpnOn) GlassColors.MintDeep else GlassColors.InkSoft,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            status?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = GlassColors.Warn, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "电脑上管理页：http://127.0.0.1:8188/workbench/admin →「账户」。\n忘记密码就让管理员在那里重置。",
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkFaint,
            )
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun Header(
    title: String,
    showBack: Boolean,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            GlassIconButton(GlassIcon.ArrowLeft, onClick = onBack, contentDescription = "返回")
            Spacer(Modifier.width(10.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = GlassColors.MintDeep, strokeWidth = 2.5.dp)
    }
}

/** 带鉴权头的图片：/api/image 和 JSON 接口一样要令牌/设备 cookie，Coil 默认请求带不上。 */
@Composable
private fun AuthedImage(
    api: WorkbenchApi,
    image: ImageRef,
    width: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = image.filename,
) {
    val context = LocalContext.current
    // 线路（局域网 / Tailscale）和令牌、设备 cookie 都算缓存 key 的一部分：
    // 只按文件名缓存的话，切服务器 / 换线路后同页缩略图还会指向旧地址。
    val identity = api.requestIdentity()
    val request = remember(identity, image.filename, image.subfolder, image.type, width) {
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
        contentDescription = contentDescription ?: image.filename,
        contentScale = contentScale,
        // 加载中/失败时给一块与页面同色系的占位，避免列表里出现纯黑洞或白块
        placeholder = ColorPainter(GlassColors.PageMid.copy(alpha = 0.75f)),
        error = ColorPainter(GlassColors.InkFaint.copy(alpha = 0.22f)),
        modifier = modifier,
    )
}

/**
 * 看图器用的大图：带明确的「加载中 / 失败可重试」状态。
 *
 * 之前用的是普通 AsyncImage + 纯色 error 占位，链路慢或被中断时看起来就是「一直转圈」，
 * 分不清在加载还是已经失败。这里把失败原因显示出来，并给一个重试按钮。
 */
@Composable
private fun ViewerImage(
    api: WorkbenchApi,
    image: ImageRef,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var attempt by remember(image) { mutableStateOf(0) }
    val identity = api.requestIdentity()
    val request = remember(identity, image.filename, image.subfolder, image.type, image.mtime, attempt) {
        ImageRequest.Builder(context)
            .data(api.imageUrl(image, 1280))
            .apply {
                api.authHeaders().forEach { (key, value) -> addHeader(key, value) }
                crossfade(true)
            }
            .build()
    }
    SubcomposeAsyncImage(
        model = request,
        contentDescription = contentDescription ?: image.filename,
        contentScale = ContentScale.Fit,
        modifier = modifier,
        // 加载中不画东西：下面垫着 480 的小图，先让用户看到内容，不白屏
        loading = {},
        error = { state ->
            val reason = state.result.throwable?.message?.take(80) ?: "网络中断或解码失败"
            // 慢链路上第一次失败很常见：自动重试一次（换回主线路），用户不用手点
            LaunchedEffect(state.result.throwable, attempt) {
                if (attempt == 0) {
                    delay(1200)
                    Endpoints.fallback()
                    attempt = 1
                }
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Column(
                    Modifier.padding(bottom = 18.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "高清图没加载出来：$reason",
                        color = GlassColors.InkSoft,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    GlassButton(onClick = {
                        // 线路可能已经失效（比如从家里换到外面）：先退回主地址再试
                        Endpoints.fallback()
                        attempt += 1
                    }) {
                        Text(
                            if (attempt == 0) "重试" else "再试一次",
                            color = GlassColors.Ink,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }                }
            }
        },
    )
}

/* ───────────────────────── 模板列表 ───────────────────────── */

@Composable
private fun DiagCard(checks: List<Pair<String, String>>?, onRetry: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("连接", style = MaterialTheme.typography.titleSmall, color = GlassColors.Ink, modifier = Modifier.weight(1f))
            GlassChip("重新检查", false, onClick = onRetry)
        }
        Spacer(Modifier.height(6.dp))
        if (checks == null) {
            Text("检查中…", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
        } else {
            checks.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(
                        label,
                        color = GlassColors.InkSoft,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.width(72.dp),
                    )
                    Text(
                        value,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (value.startsWith("❌")) GlassColors.Danger else GlassColors.Ink,
                    )
                }
            }
        }
    }
}

/** 局域网没走成时给一句能操作的话（没有就返回 null）。 */
private fun lanHintNow(): String? = when {
    Endpoints.lanPairPending -> "局域网待批准 · 去电脑「设备授权」点允许"
    Endpoints.lanAuthRequired -> "局域网口令失效 · 去「设置」填当前访问口令"
    else -> null
}

@Composable
private fun TemplatesScreen(
    api: WorkbenchApi,
    serverLabel: String,
    isAdmin: Boolean,
    lanHint: String?,
    onOpen: (String) -> Unit,
    onNeedPair: () -> Unit,
) {
    // 先吃缓存：切页签回来时直接出内容，不再白屏转圈
    var items by remember { mutableStateOf(WorkbenchStore.templates) }
    var failed by remember { mutableStateOf<String?>(null) }
    var checks by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var remaining by remember { mutableStateOf(WorkbenchStore.me?.remaining) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(WorkbenchStore.templatesAt) }
    var reload by remember { mutableStateOf(0) }
    val listState = WorkbenchStore.templatesScroll

    LaunchedEffect(reload) {
        val force = reload > 0
        if (!force && items != null &&
            !WorkbenchStore.isStale(WorkbenchStore.templatesAt, WorkbenchStore.TTL_TEMPLATES)
        ) {
            remaining = WorkbenchStore.me?.remaining ?: remaining
            updatedAt = WorkbenchStore.templatesAt
            return@LaunchedEffect
        }
        loading = true
        failed = null
        try {
            // me / templates 并发；健康检查只在模板拉失败时才补一刀（少一个 RTT）
            coroutineScope {
                val meDeferred = async { runCatching { api.me() } }
                val templatesDeferred = async { runCatching { api.templates() } }

                val me = meDeferred.await()
                me.onSuccess {
                    WorkbenchStore.saveMe(it)
                    remaining = it.remaining
                }
                val templates = templatesDeferred.await()
                val health = if (templates.isFailure) {
                    runCatching { api.health() }
                        .fold({ if (it) "✅ 通" else "❌ 返回异常" }, { "❌ ${it.message}" })
                } else {
                    "✅ 通"
                }
                checks = listOf(
                    "服务器" to serverLabel.removePrefix("http://").removePrefix("https://"),
                    "健康检查" to health,
                    "身份" to me.fold({ if (it.admin) "✅ 管理员" else "✅ 普通设备" }, { "❌ ${it.message}" }),
                    "模板" to templates.fold({ "✅ ${it.first.size} 个" }, { "❌ ${it.message}" }),
                )
                templates.onSuccess { (list, admin) ->
                    WorkbenchStore.saveTemplates(list, admin)
                    items = list
                    updatedAt = WorkbenchStore.templatesAt
                }.onFailure {
                    failed = it.message
                    // 403 = 这台设备还没被允许（未授权 / 被拒 / 被撤销）→ 去配对页重新申请
                    if ((it as? com.nanji.comfyworkbench.data.ApiException)?.code == 403) onNeedPair()
                    if (items == null) items = emptyList()
                }
            }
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
                color = GlassColors.InkSoft,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        else -> LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = LIST_BOTTOM_PAD.dp),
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
                    lanHint = lanHint,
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
    lanHint: String?,
    onRefresh: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(GlassColors.Mint))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (loading) "正在刷新…" else "已连接 · $count 个工作流",
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.Ink,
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
                color = GlassColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (lanHint != null) {
                Text(
                    lanHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassColors.Warn,
                )
            }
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
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(GlassColors.MintLight, GlassColors.Mint))),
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
                    color = GlassColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${tpl.paramCount} 个参数 · ${formatTime(tpl.updatedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.InkSoft,
                )
            }
            GlassChevron()
        }
    }
}

/* ───────────────────────── 模板表单 + 生成 ───────────────────────── */

@Composable
private fun TemplateFormScreen(api: WorkbenchApi, template: TemplateDetail, isAdmin: Boolean) {
    val values = remember(template.id) { mutableStateMapOf<String, Any?>() }
    // 种子类参数默认「每次随机」：不提交这个键，服务端会在每一批里重新随机（否则 4 张会命中缓存变成同一张）
    val randomSeeds = remember(template.id) { mutableStateMapOf<String, Boolean>() }
    // 重新进入同一个模板：上次提交的 run 如果还在跑，就直接恢复轮询、继续显示进度
    val restored = remember(template.id) { WorkbenchStore.activeRun(template.id) }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableStateOf<RunInfo?>(null) }
    var busy by remember(template.id) {
        mutableStateOf(restored != null && System.currentTimeMillis() - restored.startedAt <= MAX_POLL_MS)
    }
    var currentRunId by remember(template.id) { mutableStateOf(restored?.runId) }
    var batch by remember { mutableStateOf(1) }
    var pro by remember { mutableStateOf(false) }
    var library by remember { mutableStateOf(WorkbenchStore.prompts ?: emptyList()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    /**
     * 轮询生成任务直到结束：
     *  - 最长 30 分钟（超过就停，避免 App 在后台无限打服务器）；
     *  - 网络错误退避 1.5s → 3s，连续失败 3 次就停并给出原因；
     *  - 结束时清掉 WorkbenchStore 的恢复记录，并发生成完成/失败通知。
     */
    val pollRun: suspend (String, Long) -> Unit = poll@{ id, startedAt ->
        var failures = 0
        val deadline = startedAt + MAX_POLL_MS
        while (true) {
            if (System.currentTimeMillis() >= deadline) {
                error = "生成超时（已超过 30 分钟），请到「队列」查看结果"
                WorkbenchStore.clearActiveRun(template.id)
                Notifications.notifyRunFinished(
                    context, template.name, id, "error", 0,
                    System.currentTimeMillis() - startedAt, "轮询超时（30 分钟）",
                )
                return@poll
            }
            val info = try {
                api.run(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += 1
                if (failures >= 3) {
                    error = "连续 3 次获取生成进度失败：${e.message ?: "网络错误"}"
                    WorkbenchStore.clearActiveRun(template.id)
                    Notifications.notifyRunFinished(
                        context, template.name, id, "error", 0,
                        System.currentTimeMillis() - startedAt, e.message ?: "网络错误",
                    )
                    return@poll
                }
                delay(1500L * failures)
                continue
            }
            failures = 0
            run = info
            if (info.status != "queued" && info.status != "running") {
                WorkbenchStore.clearActiveRun(template.id)
                if (info.status == "done" || info.status == "error") {
                    Notifications.notifyRunFinished(
                        context = context,
                        templateName = template.name,
                        runId = id,
                        status = info.status,
                        imageCount = info.items.flatMap { it.images }.distinctBy { favKey(it) }.size,
                        elapsedMs = System.currentTimeMillis() - startedAt,
                        error = info.items.firstOrNull { !it.error.isNullOrBlank() }?.error,
                    )
                }
                return@poll
            }
            delay(1500L)
        }
    }

    LaunchedEffect(template.id) {
        if (!WorkbenchStore.isStale(WorkbenchStore.promptsAt, WorkbenchStore.TTL_PROMPTS)) {
            WorkbenchStore.prompts?.let { library = it }
            return@LaunchedEffect
        }
        runCatching { api.prompts() }.onSuccess {
            WorkbenchStore.savePrompts(it)
            library = it
        }
    }

    LaunchedEffect(template.id) {
        template.params.forEach { spec ->
            if (spec.random) randomSeeds[spec.key] = true
            values[spec.key] = when (spec.type) {
                "number" -> spec.default ?: 0
                "bool" -> spec.default ?: false
                "select" -> (spec.default as? String)?.takeIf { it.isNotBlank() }
                    ?: spec.options.firstOrNull().orEmpty()
                // 参考图默认留空：由用户自己上传，不沿用模板里那张
                "image" -> ""
                else -> spec.default ?: ""
            }
        }
    }

    // 只在进入页面时恢复一次；run 结束后 WorkbenchStore 会清掉这条记录
    LaunchedEffect(template.id) {
        val saved = restored ?: return@LaunchedEffect
        val elapsed = System.currentTimeMillis() - saved.startedAt
        if (saved.startedAt <= 0 || elapsed > MAX_POLL_MS) {
            WorkbenchStore.clearActiveRun(template.id)
            busy = false
            error = "上次的生成任务已超过 30 分钟，已停止跟踪（可到「队列」查看结果）"
            return@LaunchedEffect
        }
        busy = true
        currentRunId = saved.runId
        try {
            pollRun(saved.runId, saved.startedAt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "恢复生成进度失败：${e.message ?: "未知错误"}"
        } finally {
            busy = false
        }
    }

    fun isNegative(spec: ParamSpec): Boolean =
        spec.key.contains("negative", true) || spec.label.contains("负面") || spec.label.contains("反向")

    val prompts = template.params.filter { it.type == "text" && !isNegative(it) }
    val negatives = template.params.filter { it.type == "text" && isNegative(it) }
    val choices = template.params.filter { it.type == "select" }
    // 参考图单独一张卡片，放在提示词下面，普通模式也一直显示、谁都能上传
    val images = template.params.filter { it.type == "image" }
    val extras = template.params.filter {
        it.type != "text" && it.type != "select" && it.type != "image"
    }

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
        // 生成按钮固定在列表下方的布局流里（不浮动），列表最后一项不会被它和底栏遮住
        // 列表外面再包一层 36dp 渐隐：滚到视口下沿被截断的卡片自然淡出，不再是硬切边
        Box(
            Modifier
                .weight(1f)
                .fadeIntoPageBottom(36.dp),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    template.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = GlassColors.Ink,
                                )
                                Text(
                                    "${template.params.size} 个参数",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassColors.InkSoft,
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
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (pro) {
                                "专业：显示采样步数 / CFG / 采样器 / 模型 / 参考图等全部 ${template.params.size} 项参数"
                            } else {
                                "普通：只留提示词和常用下拉（其余参数用默认值）"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = GlassColors.InkFaint,
                        )
                    }
                }

                if (prompts.isNotEmpty() || negatives.isNotEmpty()) {
                    item {
                        GlassCard(Modifier.fillMaxWidth()) {
                            Text("提示词", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                            Spacer(Modifier.height(6.dp))
                            prompts.forEachIndexed { index, spec ->
                                if (index > 0) Spacer(Modifier.height(10.dp))
                                GlassTextField(
                                    value = values[spec.key]?.toString().orEmpty(),
                                    onValueChange = { values[spec.key] = it },
                                    label = spec.label,
                                    placeholder = "描述你想要的画面…",
                                    minLines = if (spec.multiline) 4 else 2,
                                    maxLines = 8,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            // 反向提示词紧跟在正向后面，普通模式也一直显示（不再塞进「专业参数」里）
                            negatives.forEachIndexed { index, spec ->
                                if (prompts.isNotEmpty() || index > 0) Spacer(Modifier.height(10.dp))
                                GlassTextField(
                                    value = values[spec.key]?.toString().orEmpty(),
                                    onValueChange = { values[spec.key] = it },
                                    label = spec.label.ifBlank { "反向提示词" },
                                    placeholder = "不想出现的画面…",
                                    minLines = 2,
                                    maxLines = 6,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            val primary = prompts.firstOrNull()
                            if (primary != null) {
                                Spacer(Modifier.height(12.dp))
                                val firstKey = primary.key
                                val current = values[firstKey]?.toString().orEmpty()
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "提示词库",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = GlassColors.InkSoft,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (current.isNotBlank()) {
                                        GlassChip(
                                            label = "＋ 存起来",
                                            selected = false,
                                            onClick = {
                                                scope.launch {
                                                    runCatching {
                                                        api.savePrompt(current, current.replace("\n", " ").take(12), template.name)
                                                    }
                                                    library = runCatching { api.prompts() }.getOrDefault(library)
                                                    WorkbenchStore.savePrompts(library)
                                                }
                                            },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                val mine = library.filter { it.template.isBlank() || it.template == template.name }
                                if (mine.isEmpty()) {
                                    Text(
                                        "这个工作流还没有收藏的提示词（输了字点「存起来」）",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = GlassColors.InkSoft,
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

                if (images.isNotEmpty()) {
                    item {
                        GlassCard(Modifier.fillMaxWidth()) {
                            Text("参考图", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                            Spacer(Modifier.height(6.dp))
                            images.forEachIndexed { index, spec ->
                                if (index > 0) Spacer(Modifier.height(12.dp))
                                ParamField(api, context, spec, values[spec.key], isAdmin) {
                                    values[spec.key] = it
                                }
                            }
                            Text(
                                "默认留空，需要时自己选一张；上传的图只用于这次生成。",
                                style = MaterialTheme.typography.labelSmall,
                                color = GlassColors.InkFaint,
                            )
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
                            Text("专业参数", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                            Spacer(Modifier.height(10.dp))
                            extras.forEachIndexed { index, spec ->
                                if (index > 0) Spacer(Modifier.height(12.dp))
                                ParamField(
                                    api = api,
                                    context = context,
                                    spec = spec,
                                    value = values[spec.key],
                                    isAdmin = isAdmin,
                                    seedRandom = if (spec.random) randomSeeds[spec.key] ?: true else null,
                                    onToggleSeedRandom = {
                                        randomSeeds[spec.key] = !(randomSeeds[spec.key] ?: true)
                                    },
                                ) { values[spec.key] = it }
                            }
                        }
                    }
                } else if (extras.isNotEmpty()) {
                    item {
                        GlassCard(Modifier.fillMaxWidth(), onClick = { pro = true }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "还有 ${extras.size} 个专业参数",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassColors.InkSoft,
                                    modifier = Modifier.weight(1f),
                                )
                                Text("展开", style = MaterialTheme.typography.bodySmall, color = GlassColors.MintDeep)
                                Spacer(Modifier.width(4.dp))
                                GlassChevron(tint = GlassColors.MintDeep)
                            }
                        }
                    }
                }

                item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text("一次生成几张", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1, 2, 4, 8).forEach { option ->
                                GlassChip(
                                    label = option.toString(),
                                    selected = batch == option,
                                    role = Role.RadioButton,
                                    onClick = { batch = option },
                                )
                            }
                        }
                    }
                }

                error?.let {
                    item { Text(it, color = GlassColors.Danger, style = MaterialTheme.typography.bodySmall) }
                }

                // 刚提交 / 恢复轮询但还没拿到第一份进度时，给一条明确的「正在恢复」提示
                if (busy && run == null) {
                    item {
                        GlassCard(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = GlassColors.MintDeep,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    if (currentRunId != null) "正在恢复生成进度…" else "正在提交…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassColors.InkSoft,
                                )
                            }
                        }
                    }
                }

                run?.let { info ->
                    item {
                        // 同一张图可能被多个 batch 引用（种子没变时 ComfyUI 命中缓存），展示时去重
                        val images = info.items.flatMap { it.images }.distinctBy { favKey(it) }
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
                                    color = GlassColors.Ink,
                                    modifier = Modifier.weight(1f),
                                )
                                if (busy) {
                                    CircularProgressIndicator(
                                        Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = GlassColors.MintDeep,
                                    )
                                }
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
                                            contentDescription = "${template.name} 生成结果",
                                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium),
                                        )
                                    }
                                }
                            }
                            info.items.firstOrNull { it.error != null }?.error?.let {
                                Spacer(Modifier.height(6.dp))
                                Text(it, color = GlassColors.Danger, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                            }
                        }
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp)
                .padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (busy) {
                GlassChip(
                    label = "取消",
                    selected = false,
                    // 还没拿到 runId（正在提交）时取消按钮禁用：没有东西可取消
                    enabled = currentRunId != null,
                    onClick = { scope.launch { runCatching { currentRunId?.let { api.cancel(it) } } } },
                )
            }
            GlassButton(
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        run = null
                        currentRunId = null
                        scope.launch {
                            val startedAt = System.currentTimeMillis()
                            try {
                                // 数值参数提交前转成真正的 Int/Double（越界夹取），不再全传字符串
                                val id = api.generate(template.id, submitValues(template, values, randomSeeds), batch)
                                currentRunId = id
                                // 先落盘再轮询：页面被销毁 / App 被杀，下次进来还能接着看
                                WorkbenchStore.saveActiveRun(id, template.id, startedAt)
                                pollRun(id, startedAt)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = "提交失败：${e.message ?: "未知错误"}"
                                Notifications.notifyRunFinished(
                                    context, template.name, "", "error", 0,
                                    System.currentTimeMillis() - startedAt, e.message ?: "提交失败",
                                )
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

/* ───────────────────────── 数值参数：显示 / 输入 / 提交 ───────────────────────── */

/**
 * 数字参数显示：
 *  - 整数不带小数点（1024.0 -> 1024）；
 *  - 小数去掉多余的 0，且不用科学计数法（1.600 -> 1.6，0.0000001 保持原样）；
 *  - 用户正在编辑的 String 原样显示，避免每敲一个字就被重排。
 */
private fun formatNumberValue(value: Any?, integer: Boolean): String = when (value) {
    null -> ""
    is String -> value
    is Number -> {
        val d = value.toDouble()
        when {
            !d.isFinite() -> value.toString()
            integer -> value.toLong().toString()
            else -> BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
        }
    }
    else -> value.toString()
}

/** 数字输入过滤：整数只留数字，小数最多一个 '.'，允许先输入 '-' / '.'。 */
private fun filterNumberInput(text: String, integer: Boolean): String {
    val negative = text.trimStart().startsWith("-")
    val body = text.replace("-", "")
    val digits = if (integer) {
        body.filter { it.isDigit() }
    } else {
        val firstDot = body.indexOf('.')
        if (firstDot < 0) {
            body.filter { it.isDigit() }
        } else {
            body.filterIndexed { index, c -> c.isDigit() || (c == '.' && index == firstDot) }
        }
    }
    return (if (negative) "-" else "") + digits
}

/** step 的小数位数（0.01 -> 2，0.5 -> 1，64 -> 0），最多 6 位，避免浮点尾巴。 */
private fun stepDecimals(step: Double?): Int {
    if (step == null || !step.isFinite() || step <= 0.0) return 0
    return BigDecimal.valueOf(step).stripTrailingZeros().scale().coerceIn(0, 6)
}

/**
 * 和服务端 `_coerce` 对齐的数字语义：
 *  - 空值 / 非法值 → null（服务端 `_apply_params` 会跳过空值，沿用模板里的值，不会报错）；
 *  - 越界不报错，直接夹到 [min, max]；
 *  - integer 转 Int（超出 Int 范围用 Long），非 integer 转 Double 并按 step 去掉浮点尾巴。
 */
private fun coerceNumberForSubmit(spec: ParamSpec, raw: Any?): Any? {
    val text = (raw as? Number)?.toString() ?: raw?.toString().orEmpty()
    if (spec.integer) {
        // 整数先按 Long 解析：种子这类 64 位整数超过 2^53 后经 Double 会丢精度
        var longValue = text.trim().toLongOrNull()
            ?: text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
            ?: return null
        spec.min?.let { if (longValue.toDouble() < it) longValue = it.toLong() }
        spec.max?.let { if (longValue.toDouble() > it) longValue = it.toLong() }
        return if (longValue in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
            longValue.toInt()
        } else {
            longValue
        }
    }
    var value = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    spec.min?.let { if (value < it) value = it }
    spec.max?.let { if (value > it) value = it }
    val decimals = stepDecimals(spec.step)
    if (decimals > 0) {
        value = BigDecimal.valueOf(value)
            .setScale(decimals, java.math.RoundingMode.HALF_UP)
            .toDouble()
    }
    return value
}

/** 生成提交用：把表单里的字符串值转成服务端期望的类型（数字 Int/Double、布尔、字符串）。 */
private fun submitValues(
    template: TemplateDetail,
    values: Map<String, Any?>,
    randomSeeds: Map<String, Boolean>,
): Map<String, Any?> = buildMap {
    template.params.forEach { spec ->
        // 「每次随机」的种子直接不提交：服务端 _apply_params 会对每一批重新取随机数，
        // 这样 4 张才会是 4 个不同的种子（提交固定种子会被 ComfyUI 缓存命中，变成同一张图）
        if (spec.random && (randomSeeds[spec.key] ?: true)) return@forEach
        val converted = when (spec.type) {
            "number" -> coerceNumberForSubmit(spec, values[spec.key])
            "bool" -> values[spec.key] as? Boolean ?: false
            "select" -> (values[spec.key] as? String)?.takeIf { it.isNotBlank() }
                ?: spec.options.firstOrNull().orEmpty()
            else -> values[spec.key]?.toString().orEmpty()
        }
        put(spec.key, converted)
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
                spec.label,
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
                modifier = Modifier.weight(1f),
            )
            GlassIconView(GlassIcon.Lock, Modifier.size(13.dp), tint = GlassColors.InkFaint)
            Spacer(Modifier.width(6.dp))
            Text(current, style = MaterialTheme.typography.bodyMedium, color = GlassColors.InkSoft)
        }
        return
    }

    // 选项少且字都不长（flow / euler 这种）才铺胶囊；模型文件名那种长选项一律收成一行
    val shortOptions = spec.options.size <= 4 && spec.options.sumOf { it.length } <= 26
    if (shortOptions) {
        Text(spec.label, style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
        Spacer(Modifier.height(6.dp))
        ChipRow(spec.options, current, onSelect = onChange)
        return
    }

    Row(
        Modifier
            .fillMaxWidth()
            .liquidGlass(RoundedCornerShape(14.dp), GlassTone.Clear, elevation = 1.dp)
            .clickable { sheet = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                spec.label,
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                current,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = GlassColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("${spec.options.size} 项", style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
        Spacer(Modifier.width(6.dp))
        GlassChevron()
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
    /** 种子类参数：null = 这个参数不是种子；true/false = 当前是否「每次随机」 */
    seedRandom: Boolean? = null,
    onToggleSeedRandom: (() -> Unit)? = null,
    onChange: (Any?) -> Unit,
) {
    when (spec.type) {
        "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    spec.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = GlassColors.Ink,
                )
                if (!isAdmin) {
                    Spacer(Modifier.width(6.dp))
                    GlassIconView(GlassIcon.Lock, Modifier.size(13.dp), tint = GlassColors.InkFaint)
                }
            }
            GlassSwitch(checked = value == true, onCheckedChange = { onChange(it) }, enabled = isAdmin)
        }

        "select" -> {
            var sheet by remember { mutableStateOf(false) }
            Column {
                Text(spec.label, style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                Spacer(Modifier.height(6.dp))
                if (spec.options.size <= 8) {
                    ChipRow(spec.options, value as? String, onSelect = { onChange(it) })
                } else {
                    GlassButton(onClick = { sheet = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            (value as? String).orEmpty().ifBlank { "选择…" },
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkSoft,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.weight(1f))
                        GlassChevron()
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

        "number" -> {
            if (spec.random && seedRandom != null) {
                // 种子：默认随机（不提交），切到固定后才把输入框里的值发给服务端
                val random = seedRandom
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlassTextField(
                        enabled = isAdmin && !random,
                        value = if (random) "" else formatNumberValue(value, spec.integer),
                        onValueChange = { text -> onChange(filterNumberInput(text, spec.integer)) },
                        label = spec.label,
                        placeholder = if (random) "每次生成随机" else null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (spec.integer) KeyboardType.Number else KeyboardType.Decimal,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    GlassChip(
                        label = if (random) "🎲 随机" else "固定",
                        selected = random,
                        role = Role.Switch,
                        onClick = { onToggleSeedRandom?.invoke() },
                    )
                }
            } else {
                GlassTextField(
                    enabled = isAdmin,
                    // 按 integer / step 规整显示：1024.0 不会显示成 1024.0，1.6 也不会被改成别的值
                    value = formatNumberValue(value, spec.integer),
                    onValueChange = { text -> onChange(filterNumberInput(text, spec.integer)) },
                    label = spec.label,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (spec.integer) KeyboardType.Number else KeyboardType.Decimal,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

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
                        // 读取、采样解码、EXIF 纠正、缩到长边 1280、JPEG 0.92 全在 IO 线程里做；
                        // 主线程只负责显示「上传中…」和最终文件名。
                        val prepared = prepareImageForUpload(context, uri)
                        val uploaded = api.uploadImage(
                            prepared.bytes,
                            "wb_${System.currentTimeMillis()}.${prepared.extension}",
                            prepared.mime,
                        )
                        name = uploaded
                        onChange(uploaded)
                    } catch (e: Exception) {
                        uploadError = e.message ?: "上传失败：未知错误"
                    } finally {
                        uploading = false
                    }
                }
            }
            Column {
                Text(spec.label, style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (name.isNotBlank()) {
                        AuthedImage(
                            api = api,
                            image = ImageRef(name, "", "input"),
                            width = 160,
                            contentDescription = "参考图 $name",
                            modifier = Modifier.size(56.dp).clip(MaterialTheme.shapes.small),
                        )
                    }
                    GlassButton(
                        onClick = {
                            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        enabled = !uploading,
                    ) {
                        GlassIconView(GlassIcon.Upload, Modifier.size(15.dp), tint = GlassColors.InkSoft)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (uploading) "上传中…" else if (name.isBlank()) "选择图片" else "换一张",
                            style = MaterialTheme.typography.labelLarge,
                            color = GlassColors.Ink,
                        )
                    }
                    if (name.isNotBlank()) {
                        Text(
                            name,
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkSoft,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                uploadError?.let { Text(it, color = GlassColors.Danger, style = MaterialTheme.typography.bodySmall) }
            }
        }

        else -> GlassTextField(
            value = value?.toString().orEmpty(),
            onValueChange = { onChange(it) },
            label = spec.label,
            minLines = if (spec.multiline) 3 else 1,
            maxLines = if (spec.multiline) 8 else 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}



/* ───────────────────────── 线路选择 ───────────────────────── */

@Composable
private fun RouteMenuDialog(
    currentLabel: String,
    currentBase: String,
    forcedPublic: Boolean,
    onAuto: () -> Unit,
    onPublic: () -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialogSurface(onDismiss = onDismiss) {
        Text(
            "线路",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "当前：$currentLabel\n$currentBase",
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkSoft,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth(), onClick = onAuto) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("自动", style = MaterialTheme.typography.bodyLarge, color = GlassColors.Ink)
                    Text(
                        "同 Wi-Fi 优先局域网；否则 Tailscale；不行再用公网兜底",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkSoft,
                    )
                }
                if (!forcedPublic) {
                    Text("当前", style = MaterialTheme.typography.labelSmall, color = GlassColors.MintDeep)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        GlassCard(Modifier.fillMaxWidth(), onClick = onPublic) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("强制公网兜底", style = MaterialTheme.typography.bodyLarge, color = GlassColors.Ink)
                    Text(
                        "一直走 Funnel 固定地址（没有管理权限）",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkSoft,
                    )
                }
                if (forcedPublic) {
                    Text("当前", style = MaterialTheme.typography.labelSmall, color = GlassColors.MintDeep)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "同 Wi-Fi 下显示 Tailscale，多半是局域网地址没探测到：去设置里填一次电脑局域网地址。",
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkFaint,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(4.dp))
    }
}

/* ───────────────────────── 切换账号 ───────────────────────── */

@Composable
private fun SwitchAccountDialog(
    accounts: List<Triple<String, String, String>>,
    current: String,
    onPick: (String) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialogSurface(onDismiss = onDismiss) {
        Text(
            "切换账号",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "点一下直接切过去，不用重新输密码",
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkFaint,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(10.dp))
        accounts.forEach { (user, _, role) ->
            val isCurrent = user.equals(current, ignoreCase = true)
            GlassCard(
                Modifier.fillMaxWidth(),
                onClick = { if (!isCurrent) onPick(user) },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            user,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = GlassColors.Ink,
                        )
                        Text(
                            if (role == "admin") "管理员" else "普通账号",
                            style = MaterialTheme.typography.labelSmall,
                            color = GlassColors.InkSoft,
                        )
                    }
                    if (isCurrent) {
                        Text(
                            "当前",
                            style = MaterialTheme.typography.labelSmall,
                            color = GlassColors.MintDeep,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(4.dp))
        GlassButton(onClick = onAdd, filled = true, modifier = Modifier.fillMaxWidth()) {
            Text("登录其他账号", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(4.dp))
    }
}

/* ───────────────────────── 图库 ───────────────────────── */

private data class GalleryItem(val image: ImageRef, val run: GalleryRun)

private data class DayGroup(val day: String, val items: List<GalleryItem>)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun GalleryScreen(api: WorkbenchApi) {
    // 缓存优先：切页签回来直接有图，不转圈
    var runs by remember { mutableStateOf(WorkbenchStore.gallery) }
    var favorites by remember { mutableStateOf(WorkbenchStore.favorites ?: emptySet()) }
    var viewer by remember { mutableStateOf<GalleryItem?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(WorkbenchStore.galleryAt) }
    var reload by remember { mutableStateOf(0) }
    // 本地分页：一次取满 200 张的元数据，先显示 60 张，点「加载更多」再加 60
    var visibleCount by remember { mutableStateOf(GALLERY_PAGE) }
    // 多选删除
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf<List<ImageRef>?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val gridState = WorkbenchStore.galleryScroll

    LaunchedEffect(reload) {
        val force = reload > 0
        if (!force && runs != null &&
            !WorkbenchStore.isStale(WorkbenchStore.galleryAt, WorkbenchStore.TTL_GALLERY)
        ) {
            updatedAt = WorkbenchStore.galleryAt
            return@LaunchedEffect
        }
        loading = true
        try {
            coroutineScope {
                val galleryDeferred = async { runCatching { api.gallery(GALLERY_FETCH_LIMIT) } }
                val favDeferred = async { runCatching { api.favorites() } }
                val gallery = galleryDeferred.await()
                val favs = favDeferred.await().getOrNull()
                favs?.let { favorites = it }
                gallery.onSuccess {
                    WorkbenchStore.saveGallery(it, favs)
                    runs = it
                    updatedAt = WorkbenchStore.galleryAt
                }.onFailure {
                    if (runs == null) runs = emptyList()
                }
            }
        } finally {
            loading = false
        }
    }

    // 后端返回的是 run，每个 run 可能多张图；先摊平成图片再分页，避免一页里某条 run 带十几张
    // 同一张图被多个 batch 引用时（旧数据 / 缓存命中）只留一份
    val allItems = remember(runs) {
        val seen = HashSet<String>()
        runs.orEmpty().flatMap { run -> run.images.map { GalleryItem(it, run) } }
            .filter { seen.add(favKey(it.image)) }
    }
    val visibleItems = remember(allItems, visibleCount) { allItems.take(visibleCount) }
    val groups = remember(visibleItems) {
        visibleItems
            .groupBy { dayLabel(it.run.createdAt) }
            .map { (day, items) -> DayGroup(day, items) }
    }
    val total = allItems.size

    fun applyDelete(images: List<ImageRef>) {
        if (images.isEmpty()) return
        scope.launch {
            try {
                val removed = api.deleteImages(images)
                val keys = images.map { favKey(it) }.toSet()
                val next = runs.orEmpty()
                    .map { run -> run.copy(images = run.images.filter { favKey(it) !in keys }) }
                    .filter { it.images.isNotEmpty() }
                runs = next
                favorites = favorites - keys
                WorkbenchStore.saveGallery(next, favorites)
                toast = "已删除 $removed 张"
                selected = emptySet()
                selecting = false
                confirmDelete = null
                viewer?.let { if (favKey(it.image) in keys) viewer = null }
            } catch (e: Exception) {
                toast = "删除失败：${e.message}"
            }
        }
    }

    when {
        runs == null -> Loading()
        groups.isEmpty() -> Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("图库还是空的", color = GlassColors.InkSoft)
            Spacer(Modifier.height(6.dp))
            Text("生成成功的图会出现在这里", style = MaterialTheme.typography.bodySmall, color = GlassColors.InkSoft)
            Spacer(Modifier.height(14.dp))
            RefreshChip(loading, onClick = { reload += 1 })
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = gridState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LIST_BOTTOM_PAD.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-head") {
                if (selecting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "已选 ${selected.size} 张",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.Ink,
                            modifier = Modifier.weight(1f),
                        )
                        GlassChip("全选", false) {
                            selected = visibleItems.map { favKey(it.image) }.toSet()
                        }
                        GlassChip("取消", false) {
                            selecting = false
                            selected = emptySet()
                        }
                        GlassButton(
                            onClick = {
                                val images = allItems.filter { favKey(it.image) in selected }.map { it.image }
                                if (images.isNotEmpty()) confirmDelete = images
                            },
                            danger = true,
                            enabled = selected.isNotEmpty(),
                        ) {
                            GlassIconView(GlassIcon.Trash, Modifier.size(15.dp), tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text("删除", color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            buildString {
                                append(if (loading) "刷新中…" else "共 $total 张")
                                if (!loading && visibleItems.size < total) append(" · 已显示 ${visibleItems.size}")
                                if (updatedAt > 0 && !loading) append(" · ${formatClock(updatedAt)} 刷新")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkSoft,
                            modifier = Modifier.weight(1f),
                        )
                        GlassChip("选择", false) { selecting = true }
                        Spacer(Modifier.width(8.dp))
                        RefreshChip(loading, onClick = { reload += 1 })
                    }
                }
            }
            groups.forEach { group ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "day-${group.day}") {
                    Text(
                        group.day,
                        style = MaterialTheme.typography.bodySmall,
                        color = GlassColors.InkSoft,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                itemsIndexed(group.items) { _, item ->
                    // 不传 key：用位置做 key，同一张图重复出现也不会撞 key 崩页面
                    val imageKey = favKey(item.image)
                    val checked = imageKey in selected
                    Box(
                        Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .combinedClickable(
                                onClick = {
                                    if (selecting) {
                                        selected = if (checked) selected - imageKey else selected + imageKey
                                    } else {
                                        toast = null
                                        viewer = item
                                    }
                                },
                                onLongClick = {
                                    if (!selecting) {
                                        selecting = true
                                        selected = selected + imageKey
                                    }
                                },
                            ),
                    ) {
                        AuthedImage(
                            api = api,
                            image = item.image,
                            width = 360,
                            contentDescription = item.run.templateName.ifBlank { item.image.filename },
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (selecting) {
                            Box(
                                Modifier
                                    .matchParentSize()
                                    .background(
                                        if (checked) GlassColors.Mint.copy(alpha = 0.30f)
                                        else Color.Black.copy(alpha = 0.10f)
                                    )
                            )
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (checked) GlassColors.Mint else Color.White.copy(alpha = 0.80f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked) GlassIconView(GlassIcon.Check, Modifier.size(14.dp), tint = Color.White)
                            }
                        }
                    }
                }
            }
            // 本地分页：数据已经一次取满（200），这里只增加可见数量，不再请求服务器
            if (visibleItems.size < total) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-more") {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassChip(
                            label = "加载更多（还有 ${total - visibleItems.size} 张）",
                            selected = false,
                            onClick = { visibleCount += GALLERY_PAGE },
                        )
                    }
                }
            }
        }
    }

    viewer?.let { item ->
        GalleryViewer(
            api = api,
            items = remember(groups) { groups.flatMap { it.items } },
            startIndex = remember(item) { groups.flatMap { it.items }.indexOf(item).coerceAtLeast(0) },
            favorites = favorites,
            onFavorites = { favorites = it },
            onClose = { viewer = null },
            onDelete = { image -> confirmDelete = listOf(image) },
            toast = toast,
        )
    }

    confirmDelete?.let { images ->
        GlassDialog(
            title = if (images.size == 1) "删除这张图片？" else "删除 ${images.size} 张图片？",
            message = "会从电脑的 output 目录里删掉，删除后不可恢复。",
            confirmLabel = "删除",
            danger = true,
            onConfirm = { applyDelete(images) },
            onDismiss = { confirmDelete = null },
        )
    }
}

/* ───────────────────────── 看图器（滑动切换 / 双指缩放 / 提示词默认隐藏） ───────────────────────── */

@Composable
private fun GalleryViewer(
    api: WorkbenchApi,
    items: List<GalleryItem>,
    startIndex: Int,
    favorites: Set<String>,
    onFavorites: (Set<String>) -> Unit,
    onClose: () -> Unit,
    onDelete: (ImageRef) -> Unit,
    toast: String?,
) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = startIndex.coerceIn(0, items.lastIndex),
        pageCount = { items.size },
    )
    var showPrompt by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var zoomed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    val page = pagerState.currentPage.coerceIn(0, items.lastIndex)
    val item = items[page]
    val image = item.image
    val run = item.run
    val key = favKey(image)

    // 大图预加载：±1 由 Pager 的 beyondViewportPageCount 组合（等于已经在加载），
    // 这里再往前/后各预取一张（±2），连续左右滑时不用每张都等网络。
    // 提前进缓存的是同一 URL（同一个 w=1280），真正显示时直接命中，不重复下载。
    val imageLoader = LocalContext.current.imageLoader
    val prefetched = remember { mutableSetOf<String>() }
    // 用 settledPage 而不是 currentPage：连续快滑时不会为中间每一页都排一堆预取，
    // 停下来的那一刻再把前后两张补进缓存（±1 由 Pager 组合时已经在加载）
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { settled ->
            listOfNotNull(items.getOrNull(settled - 2), items.getOrNull(settled + 2)).forEach { target ->
                val url = api.imageUrl(target.image, 360)
                if (!prefetched.add(url)) return@forEach
                imageLoader.enqueue(
                    coil.request.ImageRequest.Builder(context)
                        .data(url)
                        .apply { api.authHeaders().forEach { (header, value) -> addHeader(header, value) } }
                        .build(),
                )
            }
        }
    }

    // 翻页时重置缩放，否则会卡在放大状态不能滑
    LaunchedEffect(page) {
        zoomed = false
        showPrompt = false
        note = null
    }

    fun copyText(text: String, label: String) {
        if (text.isBlank()) {
            note = "这张图没有记录$label"
        } else {
            clipboard.setText(AnnotatedString(text))
            note = "已复制$label"
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(GlassColors.PageTop, GlassColors.PageMid, GlassColors.PageBottom)
                    )
                ),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
            // 顶部：关闭 / 序号（收藏、下载、删除放到下面的大按钮，避免小图标点不中）
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassIconButton(GlassIcon.Close, onClick = onClose, contentDescription = "关闭")
                Text(
                    "${page + 1} / ${items.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = GlassColors.InkSoft,
                )
                Spacer(Modifier.weight(1f))
            }

            Spacer(Modifier.height(8.dp))

            // 图片：左右滑动切换；双指放大；放大时禁止翻页
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomed,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                pageSpacing = 12.dp,
                // 预先组合左右各一页：它们的图片请求会立刻发出，滑过去时已经在缓存里
                beyondViewportPageCount = 1,
            ) { index ->
                ZoomableImage(
                    api = api,
                    image = items[index].image,
                    contentDescription = items[index].run.templateName.ifBlank { items[index].image.filename },
                    onScaleChanged = { scale -> zoomed = scale > 1.01f },
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                run.templateName.ifBlank { "未命名工作流" } + " · " + formatTime(run.createdAt),
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(8.dp))
            // 提示词默认隐藏：一个开关 + 两个复制按钮
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                GlassChip(
                    if (showPrompt) "隐藏提示词" else "显示提示词",
                    selected = showPrompt,
                    onClick = { showPrompt = !showPrompt },
                )
                GlassChip("复制正向", selected = false, onClick = { copyText(run.prompt, "正向提示词") })
                GlassChip("复制反向", selected = false, onClick = { copyText(run.negative, "反向提示词") })
            }

            if (showPrompt) {
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 168.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            if (run.prompt.isBlank()) "（没有正向提示词）" else run.prompt,
                            style = MaterialTheme.typography.bodyMedium,
                            color = GlassColors.Ink,
                        )
                    }
                    if (run.negative.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "负面：${run.negative}",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkSoft,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            // 收藏 / 下载 / 删除：改成带头文字的大按钮，点完立刻有 Toast + 状态文字
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton(
                    onClick = {
                        val want = key !in favorites
                        val prev = favorites
                        // 先乐观更新，网络失败再回滚
                        onFavorites(if (want) favorites + key else favorites - key)
                        note = if (want) "已收藏" else "已取消收藏"
                        scope.launch {
                            runCatching { api.toggleFavorite(image, want) }
                                .onSuccess { on ->
                                    // 用操作前的快照算，别用可能已经乐观更新的 favorites
                                    onFavorites(if (on) prev + key else prev - key)
                                    note = if (on) "已收藏" else "已取消收藏"
                                    android.widget.Toast.makeText(context, note, android.widget.Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { e ->
                                    onFavorites(prev)
                                    note = "收藏失败：${e.message}"
                                    android.widget.Toast.makeText(context, note, android.widget.Toast.LENGTH_LONG).show()
                                }
                        }
                    },
                    filled = key in favorites,
                ) {
                    GlassIconView(
                        GlassIcon.Heart,
                        Modifier.size(15.dp),
                        tint = if (key in favorites) Color.White else GlassColors.Danger,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (key in favorites) "已收藏" else "收藏",
                        color = if (key in favorites) Color.White else GlassColors.Ink,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                GlassButton(
                    onClick = {
                        if (downloading) return@GlassButton
                        downloading = true
                        note = "下载中…"
                        scope.launch {
                            try {
                                val bytes = api.download(image)
                                saveImageToGallery(context, bytes, image.filename)
                                note = "已保存到相册"
                                android.widget.Toast
                                    .makeText(context, "已保存到相册", android.widget.Toast.LENGTH_SHORT)
                                    .show()
                            } catch (e: Exception) {
                                note = "保存失败：${e.message}"
                                android.widget.Toast
                                    .makeText(context, note, android.widget.Toast.LENGTH_LONG)
                                    .show()
                            } finally {
                                downloading = false
                            }
                        }
                    },
                    enabled = !downloading,
                ) {
                    GlassIconView(GlassIcon.Download, Modifier.size(15.dp), tint = GlassColors.InkSoft)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (downloading) "下载中…" else "下载",
                        color = GlassColors.Ink,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Spacer(Modifier.weight(1f))
                GlassIconButton(
                    GlassIcon.Trash,
                    onClick = { onDelete(image) },
                    tint = GlassColors.Danger,
                    contentDescription = "删除这张图片",
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton(
                    onClick = {
                        if (!busy && run.templateId.isNotBlank()) {
                            busy = true
                            note = null
                            scope.launch {
                                try {
                                    // 去掉种子 + vary_seed：否则「再来一张」会命中 ComfyUI 缓存，返回同一张
                                    api.generate(run.templateId, run.params.withoutSeeds(), 1, varySeed = true)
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
                    GlassIconView(GlassIcon.Sparkles, Modifier.size(15.dp), tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (busy) "提交中…" else "按这条再来一张",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            (note ?: toast)?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.contains("失败") || it.contains("连不上")) GlassColors.Danger else GlassColors.Ok,
                )
            }
            }
        }
    }
}

/** 可双指缩放/拖动、双击复位的图片（缩放时不翻页）。 */
@Composable
private fun ZoomableImage(
    api: WorkbenchApi,
    image: ImageRef,
    contentDescription: String?,
    onScaleChanged: (Float) -> Unit,
) {
    var scale by remember(image) { mutableFloatStateOf(1f) }
    var offset by remember(image) { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val zoomState by rememberUpdatedState(scale)
    val offsetState by rememberUpdatedState(offset)
    LaunchedEffect(scale) { onScaleChanged(scale) }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(image) {
                // 只有「双指」或「已放大后的单指拖动」才消费事件：
                // 未放大时的单指左右滑要留给 Pager 翻页。
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                val newScale = (zoomState * zoomChange).coerceIn(1f, 5f)
                                val maxX = (boxSize.width * (newScale - 1f)) / 2f
                                val maxY = (boxSize.height * (newScale - 1f)) / 2f
                                val newOffset = if (newScale <= 1.001f) {
                                    Offset.Zero
                                } else {
                                    Offset(
                                        (offsetState.x + panChange.x).coerceIn(-maxX, maxX),
                                        (offsetState.y + panChange.y).coerceIn(-maxY, maxY),
                                    )
                                }
                                scale = newScale
                                offset = newOffset
                                event.changes.forEach { it.consume() }
                            }
                        } else if (zoomState > 1.01f) {
                            val panChange = event.calculatePan()
                            if (panChange != Offset.Zero) {
                                val maxX = (boxSize.width * (zoomState - 1f)) / 2f
                                val maxY = (boxSize.height * (zoomState - 1f)) / 2f
                                offset = Offset(
                                    (offsetState.x + panChange.x).coerceIn(-maxX, maxX),
                                    (offsetState.y + panChange.y).coerceIn(-maxY, maxY),
                                )
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(image) {
                detectTapGestures(
                    onDoubleTap = {
                        if (zoomState > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            contentAlignment = Alignment.Center,
        ) {
            // 先放 480 的小图（几十 KB，弱网也能秒开），高清图加载好后盖在上面
            AuthedImage(
                api = api,
                image = image,
                width = 360,
                contentScale = ContentScale.Fit,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
            )
            ViewerImage(
                api = api,
                image = image,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * 保存图片到系统相册（MediaStore）。
 *
 * 整段写盘都在 Dispatchers.IO 上执行；任何失败都会抛出带原因的中文异常，
 * 由调用方显示具体错误（不要静默成功）。openOutputStream() 返回 null 说明
 * 存储不可用/没有位置，必须当失败处理，否则会误报「已保存到相册」。
 */
private suspend fun saveImageToGallery(context: android.content.Context, bytes: ByteArray, name: String) =
    withContext(Dispatchers.IO) {
        val mime = when {
            name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) -> "image/jpeg"
            name.endsWith(".webp", true) -> "image/webp"
            else -> "image/png"
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ComfyWorkbench")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法写入相册：系统没有返回保存位置")
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法写入相册：存储不可用或没有写入权限")
            output.use { it.write(bytes) }
        } catch (e: Exception) {
            // 写失败时把刚插入的半成品记录删掉，避免相册里出现 0 字节的坏图
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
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
    isAdmin: Boolean,
    onSave: (String) -> Unit,
    onLogout: () -> Unit,
    onSwitchAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
) {
    var url by remember { mutableStateOf(initial) }
    var fallback by remember { mutableStateOf(settings.fallbackUrl) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var routeInfo by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var crashText by remember { mutableStateOf(CrashLog.lastCrash(context)) }
    var lanUrl by remember { mutableStateOf(settings.lanUrl) }
    var autoRoute by remember { mutableStateOf(settings.autoRoute) }
    var showSwitch by remember { mutableStateOf(false) }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
    }

    fun routeText(): String {
        val latency = Endpoints.activeLatencyMs
        val suffix = if (latency >= 0) " · ${latency}ms" else ""
        return "当前：${Endpoints.activeLabel(settings)}$suffix"
    }

    LaunchedEffect(Unit) {
        routeInfo = routeText()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(16.dp),
    ) {
        GlassSectionLabel("账号")

        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        settings.savedUsername.ifBlank { "未登录" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = GlassColors.Ink,
                    )
                    Text(
                        if (isAdmin) "管理员 · 看全部工作流和图片，能开账号、改权限"
                        else "普通账号 · 只看分配的工作流和自己出的图",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkSoft,
                    )
                }
                GlassChip("切换账号", false, onClick = {
                    if (settings.knownAccounts().size > 1) showSwitch = true else onAddAccount()
                })
                Spacer(Modifier.width(8.dp))
                GlassChip("退出登录", false, onClick = onLogout)
            }
        }

        if (showSwitch) {
            SwitchAccountDialog(
                accounts = settings.knownAccounts(),
                current = settings.savedUsername,
                onPick = { name ->
                    showSwitch = false
                    onSwitchAccount(name)
                },
                onAdd = {
                    showSwitch = false
                    onAddAccount()
                },
                onDismiss = { showSwitch = false },
            )
        }

        GlassSectionLabel("服务器")

        GlassCard(Modifier.fillMaxWidth()) {
            GlassTextField(
                value = url,
                onValueChange = { url = it },
                label = "主地址（外网走这个：Tailscale 固定 IP）",
                placeholder = Settings.DEFAULT_BASE,
                singleLine = true,
            )
            Spacer(Modifier.height(10.dp))
            GlassTextField(
                value = fallback,
                onValueChange = { fallback = it },
                label = "备用地址（主线路慢/不通时自动切过去，留空 = 关闭）",
                placeholder = Settings.DEFAULT_FALLBACK,
                singleLine = true,
            )
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassButton(
                    onClick = {
                        val normalized = normalizeUrl(url)
                        url = normalized
                        busy = true
                        result = null
                        settings.lanUrl = normalizeUrl(lanUrl)
                        settings.autoRoute = autoRoute
                        settings.fallbackUrl = normalizeUrl(fallback)
                        fallback = settings.fallbackUrl
                        onSave(normalized)
                        settings.baseUrl = normalized
                        scope.launch {
                            Endpoints.fallback()
                            Endpoints.resolve(context, settings)
                            routeInfo = routeText()
                            val t0 = System.currentTimeMillis()
                            val me = runCatching { api.me() }.getOrNull()
                            val cost = System.currentTimeMillis() - t0
                            result = if (me != null) {
                                "连接成功 · 单程 ${cost}ms · 线路 ${Endpoints.activeLabel(settings)}"
                            } else {
                                "连不上 $normalized（${cost}ms）：检查 Tailscale / 账号是否还有效 / 电脑是否开着"
                            }
                            busy = false
                        }
                    },
                    enabled = !busy,
                    filled = true,
                ) {
                    Text(if (busy) "测试中…" else "保存并测试", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    "保存后按左上角 ← 返回",
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassColors.InkFaint,
                )
            }
            result?.let {
                Spacer(Modifier.height(10.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.startsWith("连接成功")) GlassColors.Ok else GlassColors.Warn,
                )
            }
        }

        GlassSectionLabel("线路")

        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("自动选路", style = MaterialTheme.typography.bodyMedium, color = GlassColors.Ink)
                    Text(
                        "同 Wi-Fi 走局域网；否则 Tailscale。慢或不通时自动切公网兜底",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkSoft,
                    )
                }
                GlassSwitch(checked = autoRoute, onCheckedChange = { on ->
                    autoRoute = on
                    settings.autoRoute = on
                    scope.launch {
                        Endpoints.fallback()
                        Endpoints.resolve(context, settings)
                        routeInfo = routeText()
                    }
                })
            }
            if (autoRoute) {
                Spacer(Modifier.height(12.dp))
                GlassTextField(
                    value = lanUrl,
                    onValueChange = { lanUrl = it },
                    label = "局域网地址（留空 = 自动探测）",
                    placeholder = "http://192.168.x.x:8189",
                    singleLine = true,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassChip("重新检测", false) {
                        settings.lanUrl = normalizeUrl(lanUrl)
                        lanUrl = settings.lanUrl
                        scope.launch {
                            Endpoints.fallback()
                            Endpoints.resolve(context, settings)
                            routeInfo = routeText()
                        }
                    }
                    Text(
                        routeInfo,
                        style = MaterialTheme.typography.labelSmall,
                        color = GlassColors.InkSoft,
                    )
                }
            } else {
                Spacer(Modifier.height(10.dp))
                Text(routeInfo, style = MaterialTheme.typography.labelSmall, color = GlassColors.InkSoft)
            }
        }

        GlassSectionLabel("Tailscale")

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (Tailscale.isInstalled(context)) {
                GlassChip("打开 Tailscale", false, onClick = { Tailscale.open(context) })
            }
            GlassChip("系统 VPN 设置", false, onClick = { Tailscale.openVpnSettings(context) })
        }
        Spacer(Modifier.height(6.dp))
        GlassHint("想开机自动连，在系统设置里给 Tailscale 开「始终开启的 VPN」")

        GlassSectionLabel("诊断")

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassChip(
                label = "清空崩溃日志",
                selected = false,
                onClick = {
                    CrashLog.clear(context)
                    crashText = null
                },
            )
        }
        crashText?.let { log ->
            Spacer(Modifier.height(12.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Text("上次崩溃（把这段发给我就能定位）", style = MaterialTheme.typography.bodySmall, color = GlassColors.Danger)
                Spacer(Modifier.height(6.dp))
                Text(
                    log.lineSequence().take(8).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.InkSoft,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                GlassChip(
                    label = "复制日志",
                    selected = false,
                    onClick = { clipboard.setText(AnnotatedString(log)) },
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

// SimpleDateFormat 构造/解析都不便宜，列表里每行都 new 一个纯属浪费。
// 这几个格式化只在主线程 UI 里用，复用同一份实例即可（非线程安全，别拿到 IO 线程并发用）。
private val TimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
private val ClockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
private val DayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

internal fun formatTime(ts: Double): String {
    if (ts <= 0) return "-"
    return TimeFormat.format(Date((ts * 1000).toLong()))
}

/** 「刚刚刷新」用的时分，比如 23:26。 */
internal fun formatClock(ms: Long): String =
    if (ms <= 0) "" else ClockFormat.format(Date(ms))

private fun dayLabel(ts: Double): String {
    if (ts <= 0) return "未知日期"
    return DayFormat.format(Date((ts * 1000).toLong()))
}

/** 去掉种子类参数：交给服务端重新随机（「再来一张」必须这样，否则命中缓存返回同一张）。 */
private fun Map<String, Any?>.withoutSeeds(): Map<String, Any?> =
    filterKeys { key -> !key.substringAfterLast('.').lowercase().contains("seed") }

private fun favKey(image: ImageRef): String =
    // 服务端会把 Windows 的 image\2026-12-11 归一成 image/2026-12-11，
    // 这里必须同样归一，否则收藏状态永远对不上
    "${image.type.ifBlank { "output" }}/${image.subfolder.replace("\\", "/")}/${image.filename}"



