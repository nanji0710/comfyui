package com.nanji.comfyworkbench.ui
import androidx.compose.runtime.mutableStateListOf
import androidx.activity.compose.BackHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
    onOpenConnection: () -> Unit = {},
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
    var reload by remember { mutableStateOf(0) }
    var handledReload by remember { mutableStateOf(0) }
    val listState = WorkbenchStore.templatesScroll

    var gallery by remember { mutableStateOf(WorkbenchStore.gallery) }
    var favorites by remember { mutableStateOf(WorkbenchStore.favorites ?: emptySet()) }
    var viewerItem by remember { mutableStateOf<GalleryItem?>(null) }
    var pendingCancel by remember { mutableStateOf<QueueRun?>(null) }
    var reversing by remember { mutableStateOf(false) }
    var showStatusSheet by remember { mutableStateOf(false) }
    val localNetRequester = rememberLocalNetworkPermissionRequester()
    var reverseAutoSource by remember { mutableStateOf<String?>(null) }
    var sortMode by remember { mutableStateOf(false) }
    val sortItems = remember { mutableStateListOf<TemplateInfo>() }
    var customOrder by remember { mutableStateOf(WorkbenchStore.templateOrder()) }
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
    // 模板封面：优先取该工作流最近一次生成的作品图片；没有作品记录时退回本地占位封面。
    val latestCovers = remember(galleryItems) {
        val byId = HashMap<String, Pair<Double, ImageRef>>()
        val byName = HashMap<String, Pair<Double, ImageRef>>()
        fun take(map: HashMap<String, Pair<Double, ImageRef>>, key: String, run: GalleryRun, image: ImageRef) {
            if (key.isBlank()) return
            val current = map[key]
            if (current == null || run.createdAt >= current.first) map[key] = run.createdAt to image
        }
        galleryItems.forEach { item ->
            take(byId, item.run.templateId, item.run, item.image)
            take(byName, item.run.templateName, item.run, item.image)
        }
        byId.mapValues { it.value.second } to byName.mapValues { it.value.second }
    }
    fun coverFor(tpl: TemplateInfo): ImageRef? =
        latestCovers.first[tpl.id] ?: latestCovers.second[tpl.name]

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

    val orderedItems = remember(items, customOrder) {
        val raw = items
        if (raw == null) null else applyTemplateOrder(raw, customOrder)
    }
    BackHandler(enabled = sortMode) { sortMode = false }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        val list = orderedItems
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
                        isAdmin = isAdmin,
                        accountIsAdmin = accountIsAdmin,
                        remaining = remainingNow,
                        templateCount = items?.size ?: 0,
                        healthy = failed == null && networkAvailable,
                        loading = loading,
                        lanHint = lanHint,
                        onClick = { showStatusSheet = true },
                        onRefresh = { if (!loading) reload += 1 },
                    )
                }

                val latestDraftId = WorkbenchStore.latestDraftTemplateId()
                val continueTemplate = list.firstOrNull { it.id == latestDraftId }
                    ?: list.firstOrNull { it.id == WorkbenchStore.lastTemplate() }
                if (continueTemplate != null) {
                    val continueHasDraft = latestDraftId != null && continueTemplate.id == latestDraftId
                    val continueThumb = coverFor(continueTemplate)
                    item(key = "home-continue") {
                        val shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
                        Row(
                            Modifier
                                .padding(horizontal = 16.dp)
                                .padding(top = 10.dp)
                                .fillMaxWidth()
                                .clip(shape)
                                .background(WbColors.Surface)
                                .border(1.dp, WbColors.Line, shape)
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    onOpenTemplate(continueTemplate.id)
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (continueThumb != null) {
                                AuthedImage(
                                    api = api,
                                    image = continueThumb,
                                    width = 200,
                                    contentDescription = continueTemplate.name,
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
                                )
                            } else {
                                Image(
                                    painter = painterResource(templateFallbackCover(continueTemplate.id)),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    WbIconView(WbIcon.Clock, Modifier.size(13.dp), tint = WbColors.InkSoft)
                                    Text(
                                        "继续上次",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        fontWeight = FontWeight.SemiBold,
                                        color = WbColors.InkSoft,
                                        maxLines = 1,
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    continueTemplate.name,
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = WbColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    if (continueHasDraft) "有未提交草稿 · 继续编辑"
                                    else "上次使用 · ${lookOf(continueTemplate).tag} · 从默认提示词开始",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    color = WbColors.InkSoft,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            WbIconView(WbIcon.ChevronRight, Modifier.size(18.dp), tint = WbColors.InkFaint)
                        }
                    }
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
                                color = WbColors.Danger,
                            )
                            Spacer(Modifier.height(7.dp))
                            DiagCard(checks) { reload += 1 }
                        }
                    }
                }

                if (localNetRequester.missing) {
                    item(key = "home-perm") {
                        LocalNetworkPermissionBanner(onRequest = localNetRequester.request)
                    }
                }

                item(key = "home-start") {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        val sortActionLabel = if (sortMode) "完成" else if (list.size > 1) "排序" else null
                        SectionHead(
                            title = "开始创作",
                            actionLabel = sortActionLabel,
                            onAction = if (sortActionLabel != null) {
                                {
                                    if (sortMode) {
                                        sortMode = false
                                    } else {
                                        sortItems.clear()
                                        sortItems.addAll(list)
                                        sortMode = true
                                    }
                                }
                            } else null,
                        )
                        if (list.isEmpty()) {
                            val message = if (!networkAvailable) "当前网络不可用，请检查网络或打开 Tailscale 后重试" else failed
                            if (message == null) {
                                WbCard(Modifier.fillMaxWidth()) {
                                    Text(
                                        "还没有可用的工作流",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = WbColors.InkSoft,
                                    )
                                }
                            } else {
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (failed != null) WbColors.Danger else WbColors.InkSoft,
                                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                                )
                                DiagCard(checks) { reload += 1 }
                            }
                        } else if (sortMode) {
                            TemplateSortList(
                                api = api,
                                items = sortItems,
                                coverFor = { tpl -> coverFor(tpl) },
                                onOrderCommitted = { ids ->
                                    WorkbenchStore.saveTemplateOrder(ids)
                                    customOrder = ids
                                },
                            )
                        } else {
                            val featured = list.first()
                            FeaturedTemplateCard(featured, api = api, cover = coverFor(featured)) {
                                onOpenTemplate(featured.id)
                            }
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
                                            api = api,
                                            cover = coverFor(tpl),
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
                            icon = WbIcon.Book,
                            iconTint = WbColors.Blue,
                            title = "提示词库",
                            onClick = onOpenPrompts,
                            modifier = Modifier.weight(1f),
                        )
                        ToolBarButton(
                            icon = WbIcon.Image,
                            iconTint = WbColors.Purple,
                            title = "图片反推",
                            onClick = { reversing = true },
                            modifier = Modifier.weight(1f),
                        )
                        ToolBarButton(
                            icon = WbIcon.Sparkles,
                            iconTint = WbColors.Warn,
                            title = "小黑盒",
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
                                actionIcon = WbIcon.ChevronRight,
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
                                RecentTile(
                                    api = api,
                                    image = item.image,
                                    run = item.run,
                                    isFavorite = favKey(item.image) in favorites,
                                    onClick = { viewerItem = item },
                                )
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
    if (showStatusSheet) {
        OptionSheet(
            title = "工作站状态 · ${serverLabel.removePrefix("http://").removePrefix("https://")}",
            options = listOf("切换线路", "刷新工作流与状态", "服务器与诊断"),
            selected = null,
            onSelect = { option ->
                showStatusSheet = false
                when (option) {
                    "切换线路" -> onOpenRoute()
                    "刷新工作流与状态" -> if (!loading) reload += 1
                    "服务器与诊断" -> onOpenConnection()
                }
            },
            onDismiss = { showStatusSheet = false },
        )
    }
    pendingCancel?.let { run ->
        WbDialog(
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
        ReverseTagPage(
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

/** 按用户手动排序重排模板；不在排序列表里的新模板按服务端顺序排在末尾。 */
private fun applyTemplateOrder(items: List<TemplateInfo>, order: List<String>): List<TemplateInfo> {
    if (order.isEmpty()) return items
    val rank = order.withIndex().associate { it.value to it.index }
    return items.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
}
