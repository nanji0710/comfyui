package com.nanji.comfyworkbench.ui

import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.Me
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * 方案 B 的「创作」首页：大标题 + 线路胶囊 + 连接状态卡 + 实况任务卡 +
 * 推荐工作流卡片流 + 提示词库/作品入口 + 最近作品横滑。
 */
@Composable
internal fun HomeScreen(
    api: WorkbenchApi,
    serverLabel: String,
    isAdmin: Boolean,
    accountIsAdmin: Boolean = isAdmin,
    username: String,
    remaining: Int?,
    routeLabel: String,
    routeFallback: Boolean,
    liveLatency: Long,
    lanHint: String?,
    onOpenRoute: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenTemplate: (String) -> Unit,
    onMeLoaded: (Me) -> Unit,
    onPasswordRequired: () -> Unit,
    onOpenPrompts: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenXhhFeed: () -> Unit = {},
    refreshKey: Int = 0,
) {
    // 只有向服务端确认过的列表才渲染；同进程内从其它页切回创作页时直接复用已确认列表，
    // 后台静默刷新，不再整页转圈；磁盘缓存仅用于详情/草稿，不直接当可用工作流。
    var templatesConfirmed by remember { mutableStateOf(WorkbenchStore.templatesConfirmed) }
    var items by remember {
        mutableStateOf(if (WorkbenchStore.templatesConfirmed) WorkbenchStore.templates else null)
    }
    var failed by remember { mutableStateOf<String?>(null) }
    var checks by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var remainingNow by remember { mutableStateOf(remaining ?: WorkbenchStore.me?.remaining) }
    var loading by remember { mutableStateOf(false) }
    val loadSerial = remember { intArrayOf(0) }
    var updatedAt by remember { mutableStateOf(WorkbenchStore.templatesAt) }
    var reload by remember { mutableStateOf(0) }
    var handledReload by remember { mutableStateOf(0) }
    val listState = WorkbenchStore.templatesScroll

    var gallery by remember { mutableStateOf(WorkbenchStore.gallery) }
    var favorites by remember { mutableStateOf(WorkbenchStore.favorites ?: emptySet()) }
    var viewerItem by remember { mutableStateOf<GalleryItem?>(null) }
    var pendingCancel by remember { mutableStateOf<QueueRun?>(null) }
    var reversing by remember { mutableStateOf(false) }
    var reverseSourceSheet by remember { mutableStateOf(false) }
    var reverseAutoSource by remember { mutableStateOf<String?>(null) }
    val monitorState by RunMonitor.state.collectAsState()
    val cacheRevision by WorkbenchStore.cacheRevision.collectAsState()
    LaunchedEffect(cacheRevision) {
        if (gallery == null) gallery = WorkbenchStore.gallery
        WorkbenchStore.favorites?.let { favorites = it }
    }
    val queueRuns = monitorState?.runs ?: WorkbenchStore.queue
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val foregroundState = rememberAppForeground()
    val networkAvailable by rememberNetworkAvailable()
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    // 手机 2 列等宽卡片，宽屏/平板 3 列；避免 3 列在手机上挤压标题。
    val gridColumns = remember(screenWidthDp) { if (screenWidthDp >= 600) 3 else 2 }

    DisposableEffect(Unit) {
        RunMonitor.watch("home")
        onDispose { RunMonitor.unwatch("home") }
    }

    fun updateTemplateCheck(label: String) {
        checks = checks?.map { (key, value) -> if (key == "模板") key to label else key to value }
    }

    suspend fun refreshTemplateList(clearOnFailure: Boolean) {
        val ticket = WorkbenchStore.beginLoad("home", "templates")
        runCatching { api.templates() }
            .onSuccess { (list, admin) ->
                if (!WorkbenchStore.acceptLoad(ticket)) return@onSuccess
                WorkbenchStore.saveTemplates(list, admin)
                items = list
                updatedAt = WorkbenchStore.templatesAt
                templatesConfirmed = true
                failed = null
                updateTemplateCheck("✅ ${list.size} 个")
            }
            .onFailure { failure ->
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                if (!WorkbenchStore.acceptLoad(ticket)) return@onFailure
                val apiError = failure as? ApiException
                if (apiError?.errorCode == "password_change_required") {
                    onPasswordRequired()
                    return@onFailure
                }
                if (clearOnFailure || !templatesConfirmed) {
                    items = emptyList()
                    templatesConfirmed = false
                }
                val message = failure.message ?: "读取工作流失败"
                failed = message
                updateTemplateCheck("❌ $message")
            }
    }

    LaunchedEffect(reload) {
        val mySerial = ++loadSerial[0]
        val hasConfirmed = templatesConfirmed && items != null
        // 已有本次进程确认过的列表时静默刷新；只有首次进入或手动点刷新才显示加载态。
        if (!hasConfirmed || reload > 0) loading = true
        failed = null
        val meTicket = WorkbenchStore.beginLoad("home", "me")
        val templatesTicket = WorkbenchStore.beginLoad("home", "templates")
        try {
            coroutineScope {
                val meDeferred = async {
                    try {
                        Result.success(api.me())
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val templatesDeferred = async {
                    try {
                        Result.success(api.templates())
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val me = meDeferred.await()
                val meFresh = WorkbenchStore.acceptLoad(meTicket)
                if (meFresh) {
                    me.onSuccess {
                        onMeLoaded(it)
                        remainingNow = it.remaining
                    }
                }
                val templates = templatesDeferred.await()
                val health = if (templates.isFailure) {
                    runCatching { api.health() }
                        .fold({ if (it) "✅ 通" else "❌ 返回异常" }, { "❌ ${it.message}" })
                } else {
                    "✅ 通"
                }
                if (WorkbenchStore.acceptLoad(templatesTicket)) {
                    if (meFresh) {
                        checks = listOf(
                            "服务器" to serverLabel.removePrefix("http://").removePrefix("https://"),
                            "健康检查" to health,
                            "身份" to me.fold(
                                { if (it.admin || it.isAdminAccount) "✅ 管理员" else "✅ 普通账号" },
                                { "❌ ${it.message}" },
                            ),
                            "模板" to templates.fold({ "✅ ${it.first.size} 个" }, { "❌ ${it.message}" }),
                        )
                    }
                    templates.onSuccess { (list, admin) ->
                        WorkbenchStore.saveTemplates(list, admin)
                        items = list
                        updatedAt = WorkbenchStore.templatesAt
                        templatesConfirmed = true
                        failed = null
                        updateTemplateCheck("✅ ${list.size} 个")
                    }.onFailure {
                        val apiError = it as? ApiException
                        if (apiError?.errorCode == "password_change_required") {
                            onPasswordRequired()
                        } else {
                            val message = it.message ?: "读取工作流失败"
                            if (templatesConfirmed && items != null) {
                                // 保留上一次服务端确认过的列表，只展示刷新失败提示。
                                failed = message
                            } else {
                                items = emptyList()
                                templatesConfirmed = false
                                failed = message
                            }
                            updateTemplateCheck("❌ $message")
                        }
                    }
                }
            }
        } finally {
            // 只有当前最新的刷新流程才能清掉 loading，防止旧协程取消时覆盖新请求的状态。
            if (loadSerial[0] == mySerial) loading = false
        }
    }

    // 预热画廊 / 队列计数和最近作品；切回页面、从二级页返回或手动全局刷新时
    // 各区块并行刷新，画廊始终重新拉取，避免旧缓存命中 TTL 后界面一直停在旧列表。
    LaunchedEffect(refreshKey, reload) {
        val force = reload != handledReload
        if (force) handledReload = reload
        coroutineScope {
            launch {
                // 最近作品：先用内存缓存立即显示，再拉最新覆盖；收藏与作品并行，不因 TTL 跳过
                coroutineScope {
                    val ticket = WorkbenchStore.beginLoad("home", "gallery")
                    val favDeferred = async { runCatching { api.favorites() }.getOrNull() }
                    val galleryResult = runCatching { api.gallery(GALLERY_FETCH_LIMIT) }
                    val favsNow = favDeferred.await()
                    if (WorkbenchStore.acceptLoad(ticket)) {
                        if (favsNow != null) favorites = favsNow
                        galleryResult.onSuccess {
                            WorkbenchStore.saveGallery(it, favsNow)
                            gallery = it
                        }
                    }
                }
            }
            launch {
                if (force || WorkbenchStore.queue == null ||
                    WorkbenchStore.isStale(WorkbenchStore.queueAt, WorkbenchStore.TTL_QUEUE) ||
                    WorkbenchStore.queue?.any { it.isActive } == true
                ) {
                    runCatching { RunMonitor.refreshNow(minIntervalMs = if (force) 0L else 600L) }
                }
            }
        }
    }

    // 从二级页/管理页返回或切换线路时立即重新确认模板；停留首页期间定时静默同步
    var observedRefreshKey by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(refreshKey) {
        val previous = observedRefreshKey
        observedRefreshKey = refreshKey
        if (previous == null || previous == refreshKey) return@LaunchedEffect
        refreshTemplateList(clearOnFailure = false)
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(20_000)
            if (foregroundState.value && networkAvailable && !loading) refreshTemplateList(clearOnFailure = false)
        }
    }
    // 网络从不可用恢复后自动重试，不用用户手动点刷新。
    var wasOffline by remember { mutableStateOf(false) }
    LaunchedEffect(networkAvailable) {
        if (!networkAvailable) {
            wasOffline = true
        } else if (wasOffline) {
            wasOffline = false
            reload += 1
        }
    }

    val activeRuns = remember(queueRuns) {
        queueRuns.orEmpty().filter { it.isActive }
    }
    val hasActiveRuns = activeRuns.isNotEmpty()
    var hasSeenActiveRuns by remember { mutableStateOf(emptySet<String>()) }
    var galleryReload by remember { mutableStateOf(0) }
    val activeIdSet = activeRuns.map { it.id }.toSet()
    // 任意一个任务从队列里结束时立刻补拉一次作品，不等 TTL / 手动刷新。
    LaunchedEffect(activeIdSet) {
        if (hasSeenActiveRuns.any { it !in activeIdSet }) galleryReload += 1
        hasSeenActiveRuns = activeIdSet
    }
    LaunchedEffect(galleryReload) {
        if (galleryReload == 0) return@LaunchedEffect
        val ticket = WorkbenchStore.beginLoad("home", "gallery")
        coroutineScope {
            val favDeferred = async { runCatching { api.favorites() }.getOrNull() }
            val galleryResult = runCatching { api.gallery(GALLERY_FETCH_LIMIT) }
            val favsNow = favDeferred.await()
            if (WorkbenchStore.acceptLoad(ticket)) {
                if (favsNow != null) favorites = favsNow
                galleryResult.onSuccess {
                    WorkbenchStore.saveGallery(it, favsNow)
                    gallery = it
                }
            }
        }
    }
    var liveRunId by remember { mutableStateOf<String?>(null) }
    val activeRunsNow by rememberUpdatedState(activeRuns)
    val livePagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { if (activeRunsNow.size > 1) Int.MAX_VALUE else activeRunsNow.size.coerceAtLeast(1) },
    )
    val activeRunIds = activeRuns.map { it.id }
    LaunchedEffect(livePagerState) {
        snapshotFlow { livePagerState.settledPage }.collect { page ->
            val list = activeRunsNow
            if (list.isNotEmpty()) liveRunId = list[page % list.size].id
        }
    }
    LaunchedEffect(activeRunIds) {
        if (activeRuns.isEmpty()) {
            liveRunId = null
            return@LaunchedEffect
        }
        if (activeRuns.size > 1) {
            val desired = activeRuns.indexOfFirst { it.id == liveRunId }.let { if (it >= 0) it else 0 }
            val base = (Int.MAX_VALUE / 2 / activeRuns.size) * activeRuns.size
            val target = base + desired
            if (livePagerState.currentPage != target) livePagerState.scrollToPage(target)
        } else if (livePagerState.currentPage != 0) {
            livePagerState.scrollToPage(0)
        }
    }
    LaunchedEffect(hasActiveRuns) {
        if (!hasActiveRuns) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000)
        }
    }
    LaunchedEffect(hasActiveRuns) {
        if (!hasActiveRuns) return@LaunchedEffect
        GenerationIslandService.ensureStarted(context)
        RunMonitor.ensurePolling()
    }

    val galleryItems = remember(gallery) {
        val seen = HashSet<String>()
        gallery.orEmpty().flatMap { run -> run.images.map { image -> GalleryItem(image, run) } }
            .filter { seen.add(favKey(it.image)) }
    }
    val favCount = remember(galleryItems, favorites) {
        galleryItems.count { favKey(it.image) in favorites }
    }
    val recent = remember(galleryItems) { galleryItems.take(8) }

    fun cancelRun(run: QueueRun) {
        scope.launch {
            runCatching { api.cancel(run.id) }
                .onSuccess { cancelled ->
                    Toast.makeText(
                        context,
                        if (cancelled) "已取消生成" else "任务已经结束",
                        Toast.LENGTH_SHORT,
                    ).show()
                    runCatching { RunMonitor.refreshNow() }
                }
                .onFailure { Toast.makeText(context, "取消失败：${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        val list = items
        when {
            list == null -> Loading()
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 136.dp),
            ) {
                item(key = "home-head") {
                    LargeHead(
                        title = "创作",
                        subtitle = "${greetingText()}，${username.ifBlank { "未登录" }}",
                        actions = {
                            RoutePill(
                                label = routeLabel,
                                latencyMs = liveLatency,
                                fallback = routeFallback,
                                onClick = onOpenRoute,
                            )
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpenProfile),
                            ) {
                                GradientAvatar(username, size = 44.dp, guest = !(isAdmin || accountIsAdmin))
                            }
                        },
                    )
                }

                item(key = "home-service") {
                    ServiceCard(
                        server = serverLabel.removePrefix("http://").removePrefix("https://"),
                        isAdmin = isAdmin,
                        accountIsAdmin = accountIsAdmin,
                        remaining = remainingNow,
                        count = list.size,
                        loading = loading,
                        updatedAt = updatedAt,
                        lanHint = lanHint,
                        onRefresh = { if (!loading) reload += 1 },
                    )
                }

                if (activeRuns.isNotEmpty()) {
                    item(key = "home-live") {
                        HorizontalPager(
                            state = livePagerState,
                            modifier = Modifier.fillMaxWidth(),
                            pageSpacing = 6.dp,
                        ) { page ->
                            if (activeRuns.isEmpty()) return@HorizontalPager
                            val runIndex = page % activeRuns.size
                            val run = activeRuns[runIndex]
                            LiveTaskCard(
                                run = run,
                                elapsedSeconds = ((nowMs - (run.createdAt * 1000).toLong()) / 1000).coerceAtLeast(0),
                                pageLabel = if (activeRuns.size > 1) "${runIndex + 1}/${activeRuns.size}" else null,
                                onOpenTasks = onOpenTasks,
                                onCancel = { pendingCancel = run },
                            )
                        }
                    }
                }

                if (failed != null && list.isNotEmpty()) {
                    item(key = "home-diag") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(
                                failed ?: "刷新工作流失败",
                                style = MaterialTheme.typography.bodySmall,
                                color = GlassColors.Danger,
                            )
                            Spacer(Modifier.height(7.dp))
                            DiagCard(checks) { reload += 1 }
                        }
                    }
                }

                item(key = "home-start") {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        SectionHead(title = "开始创作")
                        if (list.isEmpty()) {
                            GlassCard(Modifier.fillMaxWidth()) {
                                Text(
                                    if (!networkAvailable) "当前网络不可用，请检查网络或打开 Tailscale 后重试"
                                    else failed ?: "还没有可用的工作流",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassColors.InkSoft,
                                )
                                Spacer(Modifier.height(10.dp))
                                DiagCard(checks) { reload += 1 }
                            }
                        } else {
                            val featured = list.first()
                            FeaturedTemplateCard(featured) { onOpenTemplate(featured.id) }
                            val rest = list.filter { it.id != featured.id }
                            rest.chunked(gridColumns).forEach { row ->
                                // 手机 2 列时最后单张铺满整行；平板 3 列保持按列宽对齐，避免出现过宽卡片。
                                val lone = row.size == 1 && gridColumns == 2
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(top = 9.dp)
                                        .height(IntrinsicSize.Min),
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    row.forEach { tpl ->
                                        TemplateCard(
                                            tpl = tpl,
                                            modifier = Modifier.weight(1f).fillMaxHeight(),
                                            onClick = { onOpenTemplate(tpl.id) },
                                        )
                                    }
                                    if (!lone) {
                                        repeat(gridColumns - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "home-tools") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ToolBarButton(
                            icon = GlassIcon.Book,
                            iconTint = GlassColors.Purple,
                            iconBg = GlassColors.PurpleSoft,
                            title = "提示词库",
                            onClick = onOpenPrompts,
                            modifier = Modifier.weight(1f),
                        )
                        ToolBarButton(
                            icon = GlassIcon.Image,
                            iconTint = GlassColors.Purple,
                            iconBg = GlassColors.PurpleSoft,
                            title = "提示词反推",
                            onClick = { reverseSourceSheet = true },
                            modifier = Modifier.weight(1f),
                        )
                        ToolBarButton(
                            icon = GlassIcon.Sparkles,
                            iconTint = GlassColors.BlueDeep,
                            iconBg = GlassColors.BlueSoft,
                            title = "小黑盒提示词",
                            onClick = onOpenXhhFeed,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (recent.isNotEmpty()) {
                    item(key = "home-recent-head") {
                        Box(Modifier.padding(horizontal = 16.dp)) {
                            SectionHead(
                                title = "最近作品",
                                actionLabel = "查看全部",
                                actionIcon = GlassIcon.ChevronRight,
                                onAction = onOpenGallery,
                            )
                        }
                    }
                    item(key = "home-recent-strip") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            recent.forEach { item ->
                                RecentTile(api, item.image, item.run, onClick = { viewerItem = item })
                            }
                        }
                    }
                    item { Spacer(Modifier.height(10.dp)) }
                }
            }
        }
    }
    viewerItem?.let { item ->
        GalleryViewer(
            api = api,
            items = galleryItems,
            startIndex = galleryItems.indexOfFirst { favKey(it.image) == favKey(item.image) }.coerceAtLeast(0),
            favorites = favorites,
            onFavorites = { updated ->
                favorites = updated
                WorkbenchStore.updateFavorites(updated)
            },
            onClose = { viewerItem = null },
        )
    }
    if (reverseSourceSheet) {
        OptionSheet(
            title = "选择图片来源",
            options = listOf("相册上传", "从作品选择"),
            selected = null,
            onSelect = { option ->
                reverseSourceSheet = false
                reverseAutoSource = option
                reversing = true
            },
            onDismiss = { reverseSourceSheet = false },
        )
    }
    pendingCancel?.let { run ->
        GlassDialog(
            title = "取消生成？",
            message = "「${run.templateName.ifBlank { "未命名工作流" }}」正在生成，取消后本次进度将丢失，需要重新提交。",
            confirmLabel = "取消生成",
            danger = true,
            onConfirm = {
                pendingCancel = null
                cancelRun(run)
            },
            onDismiss = { pendingCancel = null },
        )
    }
    if (reversing) {
        ReverseTagSheet(
            api = api,
            templates = items.orEmpty(),
            autoSource = reverseAutoSource,
            onOpenTemplate = onOpenTemplate,
            onDismiss = {
                reversing = false
                reverseAutoSource = null
            },
        )
    }
}

private fun greetingText(): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when {
        hour < 6 -> "夜深了"
        hour < 12 -> "上午好"
        hour < 18 -> "下午好"
        else -> "晚上好"
    }
}

@Composable
private fun ServiceCard(
    server: String,
    isAdmin: Boolean,
    accountIsAdmin: Boolean,
    remaining: Int?,
    count: Int,
    loading: Boolean,
    updatedAt: Long,
    lanHint: String?,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 2.dp)
            .liquidGlass(RoundedCornerShape(17.dp), GlassTone.Frost, elevation = 4.dp)
            .padding(start = 10.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(36.dp)
                .background(GlassColors.GreenSoft, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            GlassIconView(GlassIcon.Wifi, Modifier.size(20.dp), tint = GlassColors.OkInk)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (loading) "正在刷新…" else "已连接",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.Bold,
                    color = GlassColors.Ink,
                )
                IosPill(
                    if (isAdmin || accountIsAdmin) "管理员" else "普通账号",
                    if (isAdmin || accountIsAdmin) GlassColors.OkInk else GlassColors.InkSoft,
                    if (isAdmin || accountIsAdmin) GlassColors.GreenSoft else GlassColors.Fill,
                )
                IosPill(
                    remaining?.let { "剩 $it 张" } ?: "不限张数",
                    GlassColors.InkSoft,
                    GlassColors.Fill,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                buildString {
                    append(server)
                    append(" · ")
                    append(count)
                    append(" 个工作流")
                    if (updatedAt > 0) append(" · ${formatClock(updatedAt)} 刷新")
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = GlassColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (lanHint != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    lanHint,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = GlassColors.Warn,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            Modifier
                .height(44.dp)
                .liquidGlass(RoundedCornerShape(50), GlassTone.Frost, elevation = 4.dp)
                .clickable(enabled = !loading, interactionSource = null, indication = null, role = Role.Button, onClick = onRefresh)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (loading) {
                androidx.compose.material3.CircularProgressIndicator(
                    Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = GlassColors.Blue,
                )
            } else {
                GlassIconView(GlassIcon.Refresh, Modifier.size(17.dp), tint = GlassColors.BlueDeep)
            }
            Text(
                if (loading) "刷新中…" else "全局刷新",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.BlueDeep,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LiveTaskCard(
    run: QueueRun,
    elapsedSeconds: Long,
    pageLabel: String? = null,
    onOpenTasks: () -> Unit,
    onCancel: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    // status=running 即使 executing=false 也只是收尾/批次间隙，不能显示成「排队中」。
    val generating = run.status == "running" || run.isActuallyGenerating
    val progressKnown = generating && run.progress in 0..100
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF172450), Color(0xFF0E56C5), GlassColors.Blue),
                )
            )
            .padding(13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .background(if (generating) Color(0xFF8FF2BA) else Color(0xFFFFD27A), CircleShape),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (generating) "实况 · 正在生成" else "实况 · 排队中",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                buildString {
                    if (pageLabel != null) append(pageLabel).append(" · ")
                    append(if (generating) "已运行" else "已等待")
                    append(" ${formatElapsed(elapsedSeconds)}")
                },
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = Color.White.copy(alpha = 0.76f),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(13.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(Color.White.copy(alpha = 0.15f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (generating) {
                    androidx.compose.material3.CircularProgressIndicator(
                        Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.27f),
                    )
                } else {
                    GlassIconView(GlassIcon.Clock, Modifier.size(24.dp), tint = Color.White)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val finishing = generating && run.remainingCount == 0
                Text(
                    if (finishing) "${run.templateName.ifBlank { "未命名工作流" }} · 即将完成"
                    else "${run.templateName.ifBlank { "未命名工作流" }} · 剩余 ${run.remainingCount} 张",
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val statusLine = when {
                    finishing -> "正在保存生成结果…"
                    generating -> "正在生成…"
                    run.status == "queued" -> "准备提交到队列…"
                    else -> "排队中，等待前序任务完成…"
                }
                Text(
                    "$statusLine · 共 ${run.totalCount} 张",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = Color.White.copy(alpha = 0.76f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(13.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f)) {
                LiveProgressBar(if (progressKnown) run.progress else null)
            }
            if (progressKnown) {
                Text(
                    "${run.progress}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpenTasks)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "查看任务",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
            Box(
                Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onCancel)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "取消生成",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.78f),
                )
            }
        }
    }
}

/** 实况卡片进度条：有真实百分比就显示填充进度，暂未拿到进度时用循环高亮段表示进行中。 */
@Composable
private fun LiveProgressBar(progress: Int?) {
    if (progress != null) {
        val fraction by animateFloatAsState(
            targetValue = progress.coerceIn(0, 100) / 100f,
            label = "live-progress-value",
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.22f)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF9BE7FF), Color.White, Color(0xFFD4C8FF)),
                        ),
                    ),
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "live-progress")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "live-progress-phase",
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(4) { index ->
            val raw = kotlin.math.abs(phase - (index + 0.5f))
            val dist = minOf(raw, 4f - raw).coerceIn(0f, 1f)
            val alpha = 0.22f + 0.78f * (1f - dist)
            Box(
                Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = alpha)),
            )
        }
    }
}

private fun formatElapsed(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

private data class TemplateLook(
    val tag: String,
    val headline: String,
    val desc: String,
    val icon: GlassIcon,
    val tint: Color,
    val bg: Color,
)

/** 卡片文案只按服务端模板能力（是否有参考图/提示词）生成，不按具体工作流名称特调。 */
private fun lookOf(tpl: TemplateInfo): TemplateLook {
    return when {
        tpl.hasImage && tpl.hasText -> TemplateLook(
            tag = "参考图编辑",
            headline = "上传参考图，\n按描述修改",
            desc = "参考图编辑 · 保持主体",
            icon = GlassIcon.Image,
            tint = GlassColors.PurpleInk,
            bg = GlassColors.PurpleSoft,
        )
        tpl.hasImage -> TemplateLook(
            tag = "图片处理",
            headline = "上传图片，\n直接生成",
            desc = "图片处理 · 按模板处理",
            icon = GlassIcon.Image,
            tint = GlassColors.PurpleInk,
            bg = GlassColors.PurpleSoft,
        )
        tpl.hasText -> TemplateLook(
            tag = "文生图",
            headline = "把一句话\n变成一幅画",
            desc = "文生图 · 提示词创作",
            icon = GlassIcon.Sparkles,
            tint = GlassColors.BlueDeep,
            bg = GlassColors.BlueSoft,
        )
        else -> TemplateLook(
            tag = "工作流",
            headline = "开始一次\n新的创作",
            desc = "按模板参数生成",
            icon = GlassIcon.Sparkles,
            tint = GlassColors.BlueDeep,
            bg = GlassColors.BlueSoft,
        )
    }
}

@Composable
private fun FeaturedTemplateCard(tpl: TemplateInfo, onClick: () -> Unit) {
    val look = lookOf(tpl)
    val shape = RoundedCornerShape(21.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp)
            .clip(shape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF12214C), Color(0xFF1655B4), Color(0xFF69C8FF)),
                    )
                ),
        )
        // 装饰圆环（仍在卡片裁剪范围内）
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(136.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xCC82D0FF).copy(alpha = 0.55f), Color.Transparent),
                        center = Offset(260f, 30f),
                        radius = 300f,
                    ),
                ),
        )
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp)
                .size(34.dp)
                .background(Color.White.copy(alpha = 0.92f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            GlassIconView(GlassIcon.ChevronRight, Modifier.size(17.dp), tint = Color(0xFF0C3B90))
        }
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = 13.dp, top = 11.dp, end = 54.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.16f))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            GlassIconView(look.icon, Modifier.size(11.dp), tint = Color.White)
            Text(
                "推荐 · ${look.tag}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 13.dp, end = 54.dp, bottom = 11.dp),
        ) {
            Text(
                look.headline.replace("\n", ""),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    lineHeight = 23.sp,
                    letterSpacing = (-0.4).sp,
                ),
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "${tpl.name} · ${tpl.paramCount} 个参数",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TemplateCard(
    tpl: TemplateInfo,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val look = lookOf(tpl)
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(min = 116.dp)
            .liquidGlass(RoundedCornerShape(18.dp), GlassTone.Frost, elevation = 3.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(28.dp)
                    .background(look.bg, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                GlassIconView(look.icon, Modifier.size(15.dp), tint = look.tint)
            }
            Spacer(Modifier.width(7.dp))
            Text(
                look.desc,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.InkFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            tpl.name,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 16.sp),
            fontWeight = FontWeight.Bold,
            color = GlassColors.Ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "${tpl.paramCount} 个参数",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = GlassColors.InkSoft,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            GlassIconView(GlassIcon.ChevronRight, Modifier.size(13.dp), tint = GlassColors.Blue)
        }
    }
}

@Composable
private fun ToolBarButton(
    icon: GlassIcon,
    iconTint: Color,
    iconBg: Color,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .heightIn(min = 70.dp)
            .liquidGlass(RoundedCornerShape(17.dp), GlassTone.Frost, elevation = 3.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .background(iconBg, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            GlassIconView(icon, Modifier.size(16.dp), tint = iconTint)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            title,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
            fontWeight = FontWeight.Bold,
            color = GlassColors.Ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecentTile(
    api: WorkbenchApi,
    image: ImageRef,
    run: GalleryRun,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(17.dp)
    Box(
        Modifier
            .width(112.dp)
            .height(136.dp)
            .clip(shape)
            .background(GlassColors.Surface3)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        AuthedImage(
            api = api,
            image = image,
            width = 300,
            contentDescription = run.templateName.ifBlank { image.filename },
            modifier = Modifier.matchParentSize(),
        )
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Color.Transparent,
                        1f to Color(0xA8070A14),
                    )
                ),
        )
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = 9.dp, end = 9.dp, bottom = 8.dp),
        ) {
            Text(
                run.templateName.ifBlank { "未命名工作流" },
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 10.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                formatTime(run.createdAt),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = Color.White.copy(alpha = 0.76f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun DiagCard(checks: List<Pair<String, String>>?, onRetry: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "连接检查",
                style = MaterialTheme.typography.titleSmall,
                color = GlassColors.Ink,
                modifier = Modifier.weight(1f),
            )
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
