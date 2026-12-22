package com.nanji.comfyworkbench.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.BuildConfig
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.ApkDownloadManager
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.InstallOutcome
import com.nanji.comfyworkbench.data.LocalNetworkPermission
import com.nanji.comfyworkbench.data.LoginResult
import com.nanji.comfyworkbench.data.Me
import com.nanji.comfyworkbench.data.NotificationNav
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.Tailscale
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.UpdateChecker
import com.nanji.comfyworkbench.data.UrlPolicy
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.isValidVersionName
import com.nanji.comfyworkbench.data.updateCheckErrorMessage
import com.nanji.comfyworkbench.data.updateDownloadErrorMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** 本机自测用：临时把界面按「普通账号」渲染，验证管理入口与参数锁定；发版前置 false。 */
private const val GUEST_PREVIEW = false

private enum class Tab(val label: String, val icon: GlassIcon) {
    Create("创作", GlassIcon.Sparkles),
    Gallery("作品", GlassIcon.Image),
    Tasks("任务", GlassIcon.List),
    Profile("我的", GlassIcon.User),
}

private enum class SubPage { Prompts, Admin, Connection, Update, XhhFeed }

@Composable
fun AppRoot(api: WorkbenchApi, settings: Settings) {
    var tab by remember { mutableStateOf(Tab.Create) }
    var subStack by remember { mutableStateOf<List<SubPage>>(emptyList()) }
    var detail by remember { mutableStateOf<TemplateDetail?>(null) }
    var gallerySelecting by remember { mutableStateOf(false) }
    var isAdmin by remember { mutableStateOf(false) }
    // 账号角色：管理权限只由账号决定，公网/局域网/Tailscale 一视同仁
    var accountRole by remember {
        mutableStateOf(
            WorkbenchStore.me?.let { me ->
                when {
                    me.isAdminAccount -> "admin"
                    !me.accountRole.isNullOrBlank() -> me.accountRole
                    else -> ""
                }
            }.orEmpty()
        )
    }
    var baseUrl by remember { mutableStateOf(settings.baseUrl) }
    var error by remember { mutableStateOf<String?>(null) }
    // 冷启动时本地已有会话就直接进主页，再由后台校验；只有服务端明确返回 401 才回登录页。
    var pairGate by remember { mutableStateOf(!settings.hasStoredSession()) }
    // 首次管理员初始密码：服务端要求先设置新密码，令牌仍有效，成功后才能进入正常页面。
    var passwordChangeRequired by remember { mutableStateOf(WorkbenchStore.me?.passwordChangeRequired == true) }
    var routeResolved by remember { mutableStateOf(false) }
    var booting by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var routeBase by remember { mutableStateOf(Endpoints.displayBase(settings)) }
    var lanHint by remember { mutableStateOf<String?>(lanHintNow(context)) }
    var routeFallback by remember { mutableStateOf(Endpoints.activeIsFallback) }
    var routeLabel by remember { mutableStateOf(Endpoints.activeLabel(settings)) }
    var showRouteMenu by remember { mutableStateOf(false) }
    var liveLatency by remember { mutableStateOf(-1L) }
    var routeVersion by remember { mutableStateOf(0) }
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var updateDownload by remember { mutableStateOf(UpdateDownloadState()) }
    var downloadSerial by remember { mutableStateOf(0) }
    var downloadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var autoCheckUpdate by remember { mutableStateOf(settings.autoCheckUpdate) }
    var updateAutoChecked by remember { mutableStateOf(false) }
    val updateDownloader = remember { ApkDownloadManager(context) }

    val scope = rememberCoroutineScope()

    fun handleUpdateInstall(file: File) {
        when (updateDownloader.install(file)) {
            InstallOutcome.Started -> updateDownload = updateDownload.copy(installRequested = true, error = null)
            InstallOutcome.NeedsPermission -> updateDownload = updateDownload.copy(
                installRequested = false,
                error = "请允许「像素光束」安装未知应用，然后回来点「安装更新」",
            )
            InstallOutcome.Failed -> updateDownload = updateDownload.copy(
                installRequested = false,
                error = "无法启动系统安装器，请到 GitHub Release 手动下载",
            )
        }
    }

    fun checkForUpdates() {
        if (updateState is UpdateUiState.Checking) return
        val previousInfo = (updateState as? UpdateUiState.Available)?.info
        updateState = UpdateUiState.Checking
        scope.launch {
            val checkedAt = System.currentTimeMillis()
            UpdateChecker.check(BuildConfig.VERSION_CODE).fold(
                onSuccess = { info ->
                    if (info == null) {
                        updateState = UpdateUiState.UpToDate(checkedAt)
                        downloadSerial += 1
                        downloadJob?.cancel()
                        downloadJob = null
                        updateDownload = UpdateDownloadState()
                    } else {
                        val sameVersion = previousInfo?.versionName == info.versionName
                        updateState = UpdateUiState.Available(info, checkedAt)
                        if (!sameVersion) {
                            downloadSerial += 1
                            downloadJob?.cancel()
                            downloadJob = null
                            updateDownload = UpdateDownloadState()
                        }
                    }
                },
                onFailure = { error ->
                    updateState = UpdateUiState.Failed(updateCheckErrorMessage(error), checkedAt)
                },
            )
        }
    }

    fun downloadOrInstallUpdate() {
        val info = (updateState as? UpdateUiState.Available)?.info ?: return
        val ready = updateDownload.downloadedFile
        if (ready != null && ready.exists()) {
            handleUpdateInstall(ready)
            return
        }
        if (updateDownload.running || updateDownload.installRequested) return
        if (!isValidVersionName(info.versionName)) {
            updateDownload = UpdateDownloadState(error = "版本号格式异常，已取消下载")
            return
        }
        val fileName = "ComfyWorkbench-${info.versionName}.apk"
        val serial = ++downloadSerial
        downloadJob?.cancel()
        updateDownload = UpdateDownloadState(
            running = true,
            fileName = fileName,
            progress = ApkDownloadManager.Progress(),
        )
        downloadJob = scope.launch {
            val result = updateDownloader.download(info.apkDownloadUrl, fileName) { progress ->
                if (serial == downloadSerial && updateDownload.running && updateDownload.fileName == fileName) {
                    updateDownload = updateDownload.copy(progress = progress)
                }
            }
            if (serial != downloadSerial) return@launch
            val currentInfo = (updateState as? UpdateUiState.Available)?.info
            if (currentInfo?.versionName != info.versionName) return@launch
            result.fold(
                onSuccess = { file ->
                    updateDownload = updateDownload.copy(
                        running = false,
                        downloadedFile = file,
                        progress = updateDownload.progress.copy(
                            downloaded = file.length(),
                            total = file.length().coerceAtLeast(updateDownload.progress.total),
                            percentage = 100,
                        ),
                    )
                    handleUpdateInstall(file)
                },
                onFailure = { error ->
                    updateDownload = updateDownload.copy(
                        running = false,
                        error = updateDownloadErrorMessage(error),
                    )
                },
            )
        }
    }

    fun refreshRouteState() {
        routeBase = Endpoints.displayBase(settings)
        routeFallback = Endpoints.activeIsFallback
        routeLabel = Endpoints.activeLabel(settings)
        lanHint = lanHintNow(context)
        routeVersion += 1
    }

    fun push(page: SubPage) {
        subStack = subStack + page
    }

    fun pop() {
        if (subStack.isNotEmpty()) subStack = subStack.dropLast(1)
    }

    fun applyMe(me: Me, persist: Boolean = true) {
        val nextAdmin = me.admin && !GUEST_PREVIEW
        val nextRole = me.accountRole?.takeIf { it.isNotBlank() }
            ?: if (me.admin) "admin" else accountRole
        val changed = nextAdmin != isAdmin || (nextRole.isNotBlank() && nextRole != accountRole)
        isAdmin = nextAdmin
        if (nextRole.isNotBlank()) accountRole = nextRole
        // 剩余额度也要跟着刷新：首页服务卡和模板表单页都读 WorkbenchStore.me?.remaining
        val quotaChanged = WorkbenchStore.me?.remaining != me.remaining || WorkbenchStore.me?.expired != me.expired
        val cacheGate = WorkbenchStore.me?.passwordChangeRequired == true
        val passwordGateChanged = passwordChangeRequired != me.passwordChangeRequired || cacheGate != me.passwordChangeRequired
        passwordChangeRequired = me.passwordChangeRequired
        if (persist && (changed || quotaChanged || passwordGateChanged || WorkbenchStore.me == null)) {
            WorkbenchStore.saveMe(me)
        }
    }

    fun refreshAccountRole() {
        scope.launch {
            val epoch = WorkbenchStore.epoch
            runCatching { api.me() }.onSuccess { me -> if (epoch == WorkbenchStore.epoch) applyMe(me) }
        }
    }

    fun applyRoute(mode: String) {
        settings.routeMode = mode
        scope.launch {
            Endpoints.fallback()
            Endpoints.resolve(context, settings)
            refreshRouteState()
            val epoch = WorkbenchStore.epoch
            runCatching { api.me() }.onSuccess { me -> if (epoch == WorkbenchStore.epoch) applyMe(me) }
        }
    }

    fun openTemplate(id: String) {
        val cached = WorkbenchStore.detail(id)
        if (cached != null) {
            detail = cached
            // 模板参数可能被服务端更新（如新增提示词输入框）：先显示缓存，后台拉最新详情。
            scope.launch {
                val epoch = WorkbenchStore.epoch
                runCatching { api.template(id) }
                    .onSuccess {
                        if (epoch == WorkbenchStore.epoch) {
                            WorkbenchStore.saveDetail(it)
                            if (detail?.id == id) detail = it
                        }
                    }
                    .onFailure { failure ->
                        if (epoch != WorkbenchStore.epoch) return@onFailure
                        val code = (failure as? ApiException)?.code
                        if (code == 404 || code == 403) {
                            WorkbenchStore.removeDetail(id)
                            if (detail?.id == id) {
                                detail = null
                                error = if (code == 404) "工作流已下线或不存在" else "没有这个工作流的权限"
                            }
                        }
                    }
            }
        } else {
            scope.launch {
                val epoch = WorkbenchStore.epoch
                runCatching { api.template(id) }
                    .onSuccess {
                        if (epoch == WorkbenchStore.epoch) {
                            WorkbenchStore.saveDetail(it)
                            detail = it
                        }
                    }
                    .onFailure { failure ->
                        if (epoch != WorkbenchStore.epoch) return@onFailure
                        val code = (failure as? ApiException)?.code
                        if (code == 404 || code == 403) WorkbenchStore.removeDetail(id)
                        error = failure.message ?: "读取工作流失败"
                    }
            }
        }
    }

    fun openTemplateByName(name: String) {
        // 历史任务按名字回退时以服务端当前列表为准，避免命中已删除/改名的缓存
        scope.launch {
            val ticket = WorkbenchStore.beginLoad("root", "templates")
            runCatching { api.templates() }
                .onSuccess { (list, admin) ->
                    if (!WorkbenchStore.acceptLoad(ticket)) return@onSuccess
                    WorkbenchStore.saveTemplates(list, admin)
                    val id = list.firstOrNull { it.name == name }?.id
                    if (id != null) openTemplate(id) else error = "找不到工作流「$name」，可能已下线"
                }
                .onFailure { if (WorkbenchStore.acceptLoad(ticket)) error = it.message ?: "读取工作流失败" }
        }
    }

    /** 按模板 id 打开；旧任务没有 template_id 时回退按名字查找。 */
    fun openTemplateRef(id: String, name: String) {
        when {
            id.isNotBlank() -> openTemplate(id)
            name.isNotBlank() -> openTemplateByName(name)
            else -> error = "找不到该工作流，可能已下线"
        }
    }

    /** 离开模板表单：顺手清掉未提交草稿，避免下次进入时旧提示词仍留在输入框。 */
    fun closeDetail() {
        detail?.let { WorkbenchStore.clearDraft(it.id) }
        detail = null
    }

    fun resetNavigation() {
        closeDetail()
        subStack = emptyList()
        gallerySelecting = false
        tab = Tab.Create
    }

    fun dropSession(message: String) {
        GenerationIslandService.stop(context)
        RunMonitor.reset()
        settings.sessionToken = ""
        WorkbenchStore.clear()
        accountRole = ""
        passwordChangeRequired = false
        booting = message
        resetNavigation()
        pairGate = true
    }

    LaunchedEffect(pairGate, autoCheckUpdate) {
        if (!pairGate && !updateAutoChecked && autoCheckUpdate) {
            updateAutoChecked = true
            checkForUpdates()
        }
    }

    LaunchedEffect(pairGate, routeResolved) {
        if (pairGate || !routeResolved) return@LaunchedEffect
        while (true) {
            if (Endpoints.activeBase(settings).isBlank() &&
                System.currentTimeMillis() - Endpoints.lastResolvedAt > 10_000
            ) {
                runCatching { Endpoints.resolve(context, settings) }
                refreshRouteState()
            }
            val epoch = WorkbenchStore.epoch
            val started = System.currentTimeMillis()
            val meTicket = WorkbenchStore.beginLoad("root", "me")
            val meResult = runCatching { api.me() }
            val ok = meResult.isSuccess
            if (epoch == WorkbenchStore.epoch) {
                liveLatency = if (ok) System.currentTimeMillis() - started else -1
                if (WorkbenchStore.acceptLoad(meTicket)) {
                    meResult.getOrNull()?.let { me -> applyMe(me) }
                }
            }
            if (!ok && runCatching { api.sessionStatus() }.getOrNull() == 401) {
                if (epoch == WorkbenchStore.epoch) {
                    dropSession("登录已过期，或已在其他设备登录/被停用，请重新登录")
                }
                return@LaunchedEffect
            }
            // 当前线路请求失败（非 401）：由 15s 轮询重新选路，而不是在 Api.call 里静默切公网。
            if (!ok && System.currentTimeMillis() - Endpoints.lastResolvedAt > 10_000) {
                runCatching { Endpoints.resolve(context, settings) }
                refreshRouteState()
            }
            routeFallback = Endpoints.activeIsFallback
            routeLabel = Endpoints.activeLabel(settings)
            // 公网兜底只是最后手段：每隔一段时间重新选路，Tailscale 恢复后自动切回
            if (Endpoints.activeIsFallback && System.currentTimeMillis() - Endpoints.lastResolvedAt > 30_000) {
                runCatching { Endpoints.resolve(context, settings) }
                routeFallback = Endpoints.activeIsFallback
                routeLabel = Endpoints.activeLabel(settings)
                routeBase = Endpoints.displayBase(settings)
            }
            kotlinx.coroutines.delay(15000)
        }
    }

    LaunchedEffect(Unit) {
        WorkbenchStore.me?.let { me ->
            isAdmin = me.admin && !GUEST_PREVIEW
            if (me.isAdminAccount) accountRole = "admin"
            else if (!me.accountRole.isNullOrBlank()) accountRole = me.accountRole
        }
        runCatching { Endpoints.resolve(context, settings) }
        refreshRouteState()
        routeResolved = true
        // 注意：登录前不要在启动阶段自动拉起 Tailscale。
        // 同 Wi-Fi 下应该走局域网；只有登录后仍确定不在 Wi-Fi 且主线路是 Tailscale 时才提示/拉起。
        scope.launch {
            val ticket = WorkbenchStore.beginLoad("root", "templates")
            runCatching { api.templates() }.onSuccess { (list, admin) ->
                if (WorkbenchStore.acceptLoad(ticket)) WorkbenchStore.saveTemplates(list, admin)
            }
        }
        scope.launch {
            val ticket = WorkbenchStore.beginLoad("root", "gallery")
            runCatching { api.gallery(GALLERY_FETCH_LIMIT) }.onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) WorkbenchStore.saveGallery(it, null)
            }
        }
        scope.launch { runCatching { RunMonitor.refreshNow(minIntervalMs = 800L) } }
        scope.launch {
            val ticket = WorkbenchStore.beginLoad("root", "prompts")
            runCatching { api.prompts() }.onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) WorkbenchStore.savePrompts(it)
            }
        }
        // 冷启动已有会话时立即确认 /api/me：即使缓存未过期也要感知 password_change_required。
        if (!pairGate) {
            val ticket = WorkbenchStore.beginLoad("root", "me")
            runCatching { api.me() }
                .onSuccess { if (WorkbenchStore.acceptLoad(ticket)) applyMe(it) }
                .onFailure { error ->
                    if (WorkbenchStore.acceptLoad(ticket) && (error as? ApiException)?.code == 401) {
                        dropSession("登录已过期，请重新登录")
                    }
                }
        }
    }

    // Android 16+ 本地网络权限授予/撤销后（启动弹窗或从系统设置返回）立即重新选路。
    val localNetRevision = LocalNetworkPermission.revision.value
    LaunchedEffect(localNetRevision) {
        if (localNetRevision > 0 && LocalNetworkPermission.isGranted(context)) {
            runCatching { Endpoints.resolve(context, settings) }
            refreshRouteState()
            if (!pairGate) refreshAccountRole()
        }
    }

    // 只有在明确不在 Wi-Fi（移动网络）且主线路是 Tailscale、VPN 还没连时才自动唤起。
    // 同 Wi-Fi 下即使局域网暂时不可达，也不自动跳出去拉 Tailscale，避免打断登录和选路。
    LaunchedEffect(pairGate, routeBase) {
        if (!pairGate &&
            !Endpoints.isOnWifi(context) &&
            Tailscale.isTailscaleAddress(routeBase) &&
            !Tailscale.isVpnActive(context) &&
            Tailscale.isInstalled(context)
        ) {
            runCatching { Tailscale.open(context) }
        }
    }

    if (showRouteMenu) {
        RouteSheet(
            currentLabel = routeLabel,
            currentBase = Endpoints.displayBase(settings),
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

    val navRunId by NotificationNav.runId.collectAsState()
    LaunchedEffect(navRunId, pairGate, routeResolved, passwordChangeRequired) {
        if (pairGate || passwordChangeRequired || !routeResolved || navRunId.isNullOrBlank()) return@LaunchedEffect
        val target = navRunId.orEmpty()
        NotificationNav.consume()
        val info = runCatching { api.run(target) }.getOrNull()
        if (info != null) {
            val active = info.status == "queued" || info.status == "running"
            if (active && info.templateId.isNotBlank()) {
                val started = if (info.createdAt > 0) (info.createdAt * 1000).toLong() else System.currentTimeMillis()
                WorkbenchStore.saveActiveRun(info.id, info.templateId, started, "")
                val templateDetail = runCatching { api.template(info.templateId) }.getOrNull()
                if (templateDetail != null) {
                    WorkbenchStore.saveDetail(templateDetail)
                    detail = templateDetail
                    tab = Tab.Create
                    subStack = emptyList()
                    return@LaunchedEffect
                }
            }
            resetNavigation()
            tab = if (info.status == "done") Tab.Gallery else Tab.Tasks
        } else {
            resetNavigation()
            tab = Tab.Tasks
        }
    }

    if (pairGate && !passwordChangeRequired) {
        LoginScreen(api, settings, booting) { loginRole ->
            pairGate = false
            passwordChangeRequired = false
            booting = null
            baseUrl = settings.baseUrl
            resetNavigation()
            RunMonitor.reset()
            WorkbenchStore.clear()
            WorkbenchStore.setServer(settings.cacheKey())
            accountRole = loginRole.ifBlank {
                settings.knownAccounts()
                    .firstOrNull { it.first.equals(settings.savedUsername, ignoreCase = true) }
                    ?.third.orEmpty()
            }
            // LoginScreen 已经在登录成功、带着新会话完成一次 resolve；
            // 这里直接按当前 active 线路刷新状态，避免再次清空线路重复探测。
            refreshRouteState()
            scope.launch {
                val epoch = WorkbenchStore.epoch
                runCatching { api.me() }.onSuccess { me ->
                    if (epoch == WorkbenchStore.epoch) applyMe(me)
                }
            }
        }
        return
    }

    if (passwordChangeRequired) {
        ChangePasswordScreen(
            api = api,
            title = "请设置新密码",
            description = "首次登录需要先修改初始密码（至少 4 位），保存后继续使用当前会话。",
            onChanged = {
                val epoch = WorkbenchStore.epoch
                // 改密接口已经成功：先清掉本地缓存的强制改密标记，避免下次启动又误弹。
                WorkbenchStore.me?.let { cached ->
                    if (cached.passwordChangeRequired) {
                        WorkbenchStore.saveMe(cached.copy(passwordChangeRequired = false))
                    }
                }
                passwordChangeRequired = false
                runCatching { api.me() }
                    .onSuccess { me -> if (epoch == WorkbenchStore.epoch) applyMe(me) }
                    .onFailure { err ->
                        // 改密已经成功：仅本次刷新失败也先放行，后台 15s 轮询会继续刷新账号信息
                        if (epoch == WorkbenchStore.epoch) {
                            error = "刷新账号信息失败：${err.message ?: "网络错误"}"
                        }
                    }
            },
        )
        return
    }

    // 只有共享轮询刚向服务端确认存在活跃任务时才启动灵动岛；冷启动磁盘缓存不触发。
    val monitorSnapshot by RunMonitor.state.collectAsState()
    LaunchedEffect(monitorSnapshot?.updatedAt) {
        if (RunMonitor.hasFreshActive()) {
            GenerationIslandService.ensureStarted(context)
        }
    }
    // 后台轮询发现会话失效（401）：立即回登录页，不再等 15 秒一次的 /api/me 巡检。
    LaunchedEffect(monitorSnapshot?.sessionExpired) {
        if (monitorSnapshot?.sessionExpired == true && !pairGate) {
            dropSession("登录已过期，或已在其他设备登录/被停用，请重新登录")
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                // 从系统设置打开「实时通知/灵动胶囊」开关回来后，正在跑的任务要立刻补启动岛服务。
                if (!pairGate && RunMonitor.hasFreshActive()) {
                    GenerationIslandService.ensureStarted(context)
                }
                if (System.currentTimeMillis() - Endpoints.lastResolvedAt > 20_000) {
                    scope.launch {
                        runCatching { Endpoints.resolve(context, settings) }
                        refreshRouteState()
                        refreshAccountRole()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = subStack.isNotEmpty()) { pop() }
    BackHandler(enabled = subStack.isEmpty() && detail != null) { closeDetail() }

    val tabs = listOf(Tab.Create, Tab.Gallery, Tab.Tasks, Tab.Profile)
    val imeInsets = WindowInsets.ime

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawPageBackdrop() },
    ) {
        when {
            detail != null -> TemplateFormScreen(
                api = api,
                template = detail!!,
                isAdmin = isAdmin,
                onBack = { closeDetail() },
                onOpenTasks = {
                    closeDetail()
                    subStack = emptyList()
                    tab = Tab.Tasks
                },
                onOpenGallery = {
                    closeDetail()
                    subStack = emptyList()
                    tab = Tab.Gallery
                },
                onOpenCreate = {
                    closeDetail()
                    subStack = emptyList()
                    tab = Tab.Create
                },
            )
            else -> when (tab) {
                Tab.Create -> HomeScreen(
                    api = api,
                    serverLabel = routeBase,
                    isAdmin = isAdmin,
                    accountIsAdmin = isAdmin || accountRole.equals("admin", ignoreCase = true),
                    username = settings.savedUsername,
                    remaining = WorkbenchStore.me?.remaining,
                    routeLabel = routeLabel,
                    routeFallback = routeFallback,
                    liveLatency = liveLatency,
                    lanHint = lanHint,
                    onOpenRoute = { showRouteMenu = true },
                    onOpenProfile = {
                        subStack = emptyList()
                        tab = Tab.Profile
                    },
                    onOpenTemplate = { openTemplate(it) },
                    onMeLoaded = { me -> applyMe(me) },
                    onPasswordRequired = { passwordChangeRequired = true },
                    onOpenPrompts = { push(SubPage.Prompts) },
                    onOpenGallery = {
                        subStack = emptyList()
                        tab = Tab.Gallery
                    },
                    onOpenTasks = {
                        subStack = emptyList()
                        tab = Tab.Tasks
                    },
                    onOpenXhhFeed = { push(SubPage.XhhFeed) },
                    refreshKey = routeVersion * 31 + subStack.hashCode(),
                )
                Tab.Gallery -> GalleryScreen(
                    api = api,
                    onGoCreate = { tab = Tab.Create },
                    onSelectingChange = { gallerySelecting = it },
                )
                Tab.Tasks -> QueueScreen(
                    api = api,
                    onGoGenerate = { tab = Tab.Create },
                    onOpenGallery = { tab = Tab.Gallery },
                    onOpenTemplate = { id, name -> openTemplateRef(id, name) },
                )
                Tab.Profile -> ProfileScreen(
                    api = api,
                    settings = settings,
                    isAdmin = isAdmin,
                    accountIsAdmin = isAdmin || accountRole.equals("admin", ignoreCase = true),
                    permissionRevision = localNetRevision,
                    routeLabel = routeLabel,
                    routeBase = routeBase,
                    liveLatency = liveLatency,
                    onOpenRoute = { showRouteMenu = true },
                    onOpenPrompts = { push(SubPage.Prompts) },
                    onOpenGallery = {
                        subStack = emptyList()
                        tab = Tab.Gallery
                    },
                    onOpenAdmin = { push(SubPage.Admin) },
                    onOpenConnection = { push(SubPage.Connection) },
                    onOpenUpdate = { push(SubPage.Update) },
                    updateAvailableVersion = (updateState as? UpdateUiState.Available)?.info?.versionName,
                    onSwitchAccount = { name ->
                        GenerationIslandService.stop(context)
                        RunMonitor.reset()
                        val token = settings.tokenFor(name)
                        subStack = emptyList()
                        if (token.isNullOrBlank()) {
                            settings.savedUsername = name
                            settings.sessionToken = ""
                            WorkbenchStore.clear()
                            accountRole = ""
                            passwordChangeRequired = false
                            pairGate = true
                        } else {
                            settings.sessionToken = token
                            settings.savedUsername = name
                            WorkbenchStore.clear()
                            WorkbenchStore.setServer(settings.cacheKey())
                            passwordChangeRequired = false
                            resetNavigation()
                            val epoch = WorkbenchStore.epoch
                            scope.launch {
                                val result = runCatching { api.me() }
                                result.onSuccess { me -> if (epoch == WorkbenchStore.epoch) applyMe(me) }
                                val err = result.exceptionOrNull()
                                if (epoch == WorkbenchStore.epoch) {
                                    if (err is ApiException && err.code == 401) {
                                        // 仅明确 401 才认为会话失效并移除保存的账号
                                        settings.forgetAccount(name)
                                        settings.sessionToken = ""
                                        accountRole = ""
                                        passwordChangeRequired = false
                                        pairGate = true
                                    } else if (err != null) {
                                        // 网络/线路错误：保留账号和会话，只提示，不误删
                                        error = "切换账号失败：${err.message ?: "网络错误"}"
                                    }
                                }
                                refreshRouteState()
                            }
                        }
                    },
                    onAddAccount = {
                        GenerationIslandService.stop(context)
                        RunMonitor.reset()
                        resetNavigation()
                        pairGate = true
                    },
                    onLogout = {
                        GenerationIslandService.stop(context)
                        RunMonitor.reset()
                        val session = settings.sessionToken
                        scope.launch { api.logout(session) }
                        settings.forgetAccount(settings.savedUsername)
                        settings.sessionToken = ""
                        WorkbenchStore.clear()
                        WorkbenchStore.setServer(settings.cacheKey())
                        accountRole = ""
                        passwordChangeRequired = false
                        resetNavigation()
                        pairGate = true
                    },
                    refreshKey = routeVersion * 31 + subStack.hashCode(),
                )
            }
        }

        // 二级页面覆盖层：底下主页面保持组合，返回时滚动/表单状态不丢
        subStack.lastOrNull()?.let { page ->
            Box(Modifier.fillMaxSize().background(GlassColors.Bg)) {
                when (page) {
                    SubPage.Prompts -> PromptLibraryScreen(
                        api = api,
                        isAdmin = isAdmin,
                        onBack = { pop() },
                    )
                    SubPage.Admin -> AdminRoot(
                        api = api,
                        isAdmin = isAdmin,
                        currentUsername = settings.savedUsername,
                        onBack = { pop() },
                    )
                    SubPage.Update -> UpdateScreen(
                        state = updateState,
                        download = updateDownload,
                        autoCheck = autoCheckUpdate,
                        onAutoCheckChange = { checked ->
                            autoCheckUpdate = checked
                            settings.autoCheckUpdate = checked
                            if (checked && updateState is UpdateUiState.Idle) checkForUpdates()
                        },
                        onCheck = { checkForUpdates() },
                        onDownloadOrInstall = { downloadOrInstallUpdate() },
                        onBack = { pop() },
                    )
                    SubPage.XhhFeed -> XhhFeedScreen(
                        api = api,
                        isAdmin = isAdmin,
                        onBack = { pop() },
                    )
                    SubPage.Connection -> ConnectionScreen(
                        api = api,
                        settings = settings,
                        initial = baseUrl,
                        isAdmin = isAdmin,
                        permissionRevision = localNetRevision,
                        routeVersion = routeVersion,
                        onBack = { pop() },
                        onSave = { url, _ ->
                            baseUrl = url
                        },
                        onBindingCleared = {
                            // 主/备用/局域网地址变化时 Settings 已清空旧凭据与证书 pin：
                            // 丢掉旧账号缓存，回到登录页重新验证服务器身份。
                            GenerationIslandService.stop(context)
                            RunMonitor.reset()
                            baseUrl = settings.baseUrl
                            WorkbenchStore.clear()
                            WorkbenchStore.setServer(settings.cacheKey())
                            Endpoints.fallback()
                            accountRole = ""
                            isAdmin = false
                            subStack = emptyList()
                            resetNavigation()
                            pairGate = true
                        },
                        onRouteChanged = {
                            refreshRouteState()
                            refreshAccountRole()
                        },
                        onRequestResolve = {
                            scope.launch {
                                runCatching { Endpoints.resolve(context, settings) }
                                refreshRouteState()
                                refreshAccountRole()
                            }
                        },
                    )
                }
            }
        }

        if (detail == null && subStack.isEmpty() && !(tab == Tab.Gallery && gallerySelecting)) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .hideWhenImeVisible(imeInsets)
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 5.dp),
            ) {
                GlassBottomBar(
                    items = tabs.map { GlassTab(it.icon, it.label) },
                    selectedIndex = tabs.indexOf(tab),
                    onSelect = { i ->
                        tab = tabs[i]
                        closeDetail()
                        subStack = emptyList()
                        gallerySelecting = false
                    },
                )
            }
        }

        booting?.let { hint ->
            if (!pairGate) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 6.dp),
                ) {
                    GlassChip(hint, false, onClick = {})
                }
            }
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

/** 键盘可见时把自身高度压成 0（底栏收起），只在 layout 阶段读取 ime。 */
private fun Modifier.hideWhenImeVisible(insets: WindowInsets): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (insets.getBottom(this) > 0) {
        layout(placeable.width, 0) {}
    } else {
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}

/* ───────────────────────── 登录页（方案 B） ───────────────────────── */

@Composable
private fun LoginScreen(
    api: WorkbenchApi,
    settings: Settings,
    initialStatus: String?,
    onDone: (String) -> Unit,
) {
    var url by remember { mutableStateOf(settings.baseUrl) }
    var lanUrl by remember { mutableStateOf(settings.lanUrl) }
    var fallback by remember { mutableStateOf(settings.fallbackUrl) }
    val initialBase = remember { settings.baseUrl }
    val initialFallback = remember { settings.fallbackUrl }
    val initialLan = remember { settings.lanUrl }
    var username by remember { mutableStateOf(settings.savedUsername) }
    var password by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(initialStatus) }
    var busy by remember { mutableStateOf(false) }
    var mustChangePassword by remember { mutableStateOf(false) }
    var pendingLoginRole by remember { mutableStateOf("user") }
    var vpnOn by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tailscaleInstalled = remember { Tailscale.isInstalled(context) }

    LaunchedEffect(Unit) {
        while (true) {
            vpnOn = Tailscale.isVpnActive(context)
            kotlinx.coroutines.delay(2000)
        }
    }

    fun normalizeUrl(raw: String): String = UrlPolicy.normalize(raw)

    fun submit() {
        if (busy) return
        if (username.isBlank() || password.isBlank()) {
            status = "先填用户名和密码"
            return
        }
        val normalizedBase = normalizeUrl(url)
        if (normalizedBase.isBlank()) {
            status = "主地址必须是有效的 https:// 地址（不支持 http://）"
            return
        }
        val normalizedFallback = normalizeUrl(fallback)
        if (fallback.isNotBlank() && normalizedFallback.isBlank()) {
            status = "备用地址只支持 https://"
            return
        }
        val normalizedLan = normalizeUrl(lanUrl)
        if (lanUrl.isNotBlank() && normalizedLan.isBlank()) {
            status = "局域网地址只支持 https://"
            return
        }
        busy = true
        status = "正在登录…"
        scope.launch {
            try {
                val baseChanged = normalizedBase != normalizeUrl(initialBase)
                val staleFallback = normalizeUrl(initialFallback)
                val staleLan = normalizeUrl(initialLan)
                // 换主地址时，页面上预填的旧备用/局域网地址不能写回设置（旧服务器 LAN 会拿到新会话）
                val effectiveFallback = if (baseChanged && normalizedFallback == staleFallback) "" else normalizedFallback
                val effectiveLan = if (baseChanged && normalizedLan == staleLan) "" else normalizedLan
                settings.updateServerAddresses(normalizedBase, effectiveFallback, effectiveLan)
                // 本次登录从头用无凭据 health 重新验证所有候选，绝不复用上一次 resolve 的内存缓存
                Endpoints.resetVerification()
                url = settings.baseUrl
                fallback = settings.fallbackUrl
                lanUrl = settings.lanUrl

                // 固定服务器身份：serverId 为空时只从主地址 health 建立；已有固定值绝不覆盖。
                if (settings.serverId.isBlank()) {
                    val id = Endpoints.establishPrimaryIdentity(settings, 8000)
                    if (id.isNullOrBlank()) {
                        status = "无法连接主地址，未能确认服务器身份"
                        return@launch
                    }
                } else {
                    // 主地址可达且一致就标记 verified；不一致/不可达则不覆盖原固定值，
                    // 后续只允许通过独立 health 校验且匹配该固定值的候选线路登录。
                    Endpoints.establishPrimaryIdentity(settings, 8000)
                }

                val lan = settings.lanUrl
                // 只有当前确实在 Wi-Fi 上才尝试局域网；室外移动网络直接跳过，避免白等 2.5s 超时
                val onWifi = Endpoints.isOnWifi(context)
                val preferLan = lan.isNotBlank() && onWifi
                val candidates = buildList {
                    if (preferLan) add(lan)
                    add(settings.baseUrl)
                    if (onWifi && !preferLan) add(lan)
                    add(settings.fallbackUrl)
                }.map { normalizeUrl(it) }.filter { it.isNotBlank() }.distinct()

                // 每个候选（包括主/备用地址本身）都必须用无凭据 health 拿出与固定 server_id
                // 一致的证明，验证通过后 forceBase/api.login 才会发送密码。
                // Tailscale 可能经 DERP 中转，握手耗时可达数秒，超时不能按局域网标准卡死。
                val lanBase = normalizeUrl(settings.lanUrl)
                val fallbackBase = normalizeUrl(settings.fallbackUrl)
                val verifiedCandidates = mutableListOf<String>()
                for (base in candidates) {
                    val timeout = when (base) {
                        lanBase -> 2500
                        else -> 8000
                    }
                    val ok = Endpoints.verifyRoute(base, settings, timeout)
                    if (ok) verifiedCandidates.add(base)
                }
                if (verifiedCandidates.isEmpty()) {
                    status = "服务器身份校验失败：候选地址与已固定的 server_id 不一致或连不上"
                    return@launch
                }

                var lastError: Exception? = null
                var loginResult: LoginResult? = null
                for (base in verifiedCandidates) {
                    try {
                        if (!Endpoints.forceBase(base, settings)) continue
                        loginResult = api.login(username.trim(), password, connectTimeoutMs = 4000, readTimeoutMs = 10000)
                        break
                    } catch (e: com.nanji.comfyworkbench.data.ApiException) {
                        lastError = e
                        // 账号密码/权限错误或服务器身份不一致换线路也没用，直接提示
                        if (e.code == 401 || e.code == 403 || e.errorCode == "server_id_mismatch") break
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
                if (loginResult == null) {
                    Endpoints.fallback()
                    status = (lastError?.message ?: "登录失败") +
                        "\n试过：" + verifiedCandidates.joinToString("、") { it.removePrefix("http://").removePrefix("https://") }
                    return@launch
                }
                val loginRole = loginResult.account?.optString("role").orEmpty().trim().ifBlank { "user" }
                settings.savedUsername = username.trim()
                settings.rememberAccount(
                    username.trim(),
                    settings.sessionToken,
                    loginRole,
                )
                if (loginResult.passwordChangeRequired) {
                    // 首次初始密码：先展示设置新密码界面，成功后继续登录完成流程
                    pendingLoginRole = loginRole
                    status = null
                    mustChangePassword = true
                    return@launch
                }
                WorkbenchStore.clear()
                // 保留刚登录成功的线路作为 /api/info 的入口，解析完再按规则决定最终线路。
                // 不再先 fallback() 清空，否则会丢掉登录成功的公网/局域网线路并重复超时。
                Endpoints.resolve(context, settings)
                status = null
                onDone(loginRole)
            } catch (e: Exception) {
                status = e.message ?: "登录失败"
            } finally {
                busy = false
            }
        }
    }

    if (mustChangePassword) {
        ChangePasswordScreen(
            api = api,
            title = "设置新密码",
            description = "首次登录需要为账号设置新密码（至少 4 位），保存后进入工作台。",
            initialError = status,
            onChanged = {
                val role = pendingLoginRole.ifBlank { "user" }
                WorkbenchStore.clear()
                // 保留刚登录成功的线路作为 /api/info 的入口，解析完再按规则决定最终线路。
                Endpoints.resolve(context, settings)
                status = null
                onDone(role)
            },
        )
        return
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(GlassColors.PageTop, GlassColors.Bg),
                )
            ),
    ) {
        // 右上/左下柔光
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        0f to Color(0x3D4CAEFF),
                        1f to Color.Transparent,
                        center = androidx.compose.ui.geometry.Offset(900f, -80f),
                        radius = 900f,
                    )
                ),
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 22.dp),
        ) {
            Spacer(Modifier.height(42.dp))
            Box(
                Modifier
                    .size(64.dp)
                    .shadow(14.dp, RoundedCornerShape(20.dp), clip = false, ambientColor = Color(0x400A7CFF), spotColor = Color(0x550A7CFF))
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF65BEFF), GlassColors.Blue, Color(0xFF5559EA)))),
                contentAlignment = Alignment.Center,
            ) {
                GlassIconView(GlassIcon.Sparkles, Modifier.size(34.dp), tint = Color.White)
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "连接你的\n创作工作站",
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 30.sp,
                    lineHeight = 32.sp,
                    letterSpacing = (-1.2).sp,
                ),
                fontWeight = FontWeight.Bold,
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(22.dp))

            // 登录卡片：账号 / 密码 / 高级地址
            Column(
                Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(23.dp), GlassTone.Frost, elevation = 10.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                LoginField(
                    label = "服务器地址",
                    icon = GlassIcon.Globe,
                    value = url,
                    onValueChange = { url = it },
                    placeholder = Settings.DEFAULT_BASE.ifBlank { "https://服务器地址:8189" },
                    keyboardType = KeyboardType.Uri,
                )
                LoginDivider()
                LoginField(
                    label = "用户名",
                    icon = GlassIcon.User,
                    value = username,
                    onValueChange = { username = it },
                    placeholder = "用户名",
                    keyboardType = KeyboardType.Text,
                )
                LoginDivider()
                LoginField(
                    label = "密码",
                    icon = GlassIcon.Lock,
                    value = password,
                    onValueChange = { password = it },
                    placeholder = "密码",
                    keyboardType = KeyboardType.Password,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailing = {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    showPassword = !showPassword
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            GlassIconView(
                                if (showPassword) GlassIcon.EyeOff else GlassIcon.Eye,
                                Modifier.size(18.dp),
                                tint = GlassColors.InkFaint,
                            )
                        }
                    },
                )
                LoginDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                            showAdvanced = !showAdvanced
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    GlassIconView(
                        if (showAdvanced) GlassIcon.ChevronDown else GlassIcon.ChevronRight,
                        Modifier.size(15.dp),
                        tint = GlassColors.Blue,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        "局域网与备用地址",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = GlassColors.Blue,
                    )
                }
                if (showAdvanced) {
                    LoginDivider()
                    LoginField(
                        label = "局域网地址（可留空）",
                        icon = GlassIcon.Wifi,
                        value = lanUrl,
                        onValueChange = { lanUrl = it },
                        placeholder = "自动探测，如 https://192.168.x.x:8189",
                        keyboardType = KeyboardType.Uri,
                    )
                    LoginDivider()
                    LoginField(
                        label = "备用公网地址",
                        icon = GlassIcon.Link,
                        value = fallback,
                        onValueChange = { fallback = it },
                        placeholder = Settings.DEFAULT_FALLBACK.ifBlank { "https://xxx.ts.net" },
                        keyboardType = KeyboardType.Uri,
                    )
                    LoginDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "服务器轮换自签证书后，需要重置证书信任再登录",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = GlassColors.InkFaint,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        MiniButton(
                            label = "重置证书信任",
                            color = GlassColors.InkSoft,
                            background = GlassColors.Surface3,
                            onClick = {
                                settings.resetCertPins()
                                Endpoints.resetVerification()
                                status = "证书信任已重置，请重新登录"
                            },
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                GlassButton(
                    onClick = { submit() },
                    enabled = !busy,
                    filled = true,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 14.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("登录中…", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    } else {
                        Text("登录", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                        Spacer(Modifier.width(4.dp))
                        GlassIconView(GlassIcon.ChevronRight, Modifier.size(17.dp), tint = Color.White)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (tailscaleInstalled) {
                Spacer(Modifier.height(13.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(GlassColors.Surface.copy(alpha = 0.78f), RoundedCornerShape(15.dp))
                        .border(1.dp, GlassColors.Line.copy(alpha = 0.55f), RoundedCornerShape(15.dp))
                        .padding(start = 13.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconView(
                        GlassIcon.Wifi,
                        Modifier.size(18.dp),
                        tint = if (vpnOn) GlassColors.OkInk else GlassColors.InkSoft,
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        if (vpnOn) "Tailscale 已连接" else "Tailscale 未连接",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = if (vpnOn) GlassColors.OkInk else GlassColors.InkSoft,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (vpnOn) GlassColors.Surface3 else GlassColors.GreenSoft)
                            .clickable(enabled = !vpnOn, interactionSource = null, indication = null, role = Role.Button) {
                                if (!vpnOn) Tailscale.open(context)
                            }
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (vpnOn) "已连接" else "打开",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = if (vpnOn) GlassColors.InkSoft else GlassColors.OkInk,
                        )
                    }
                }
            }

            status?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    color = GlassColors.Warn,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            Spacer(Modifier.height(18.dp))
        }
    }
}

/** 首次强制改密界面：两次输入至少 4 位，调用当前会话的 /api/me/password。 */
@Composable
private fun ChangePasswordScreen(
    api: WorkbenchApi,
    title: String,
    description: String,
    initialError: String? = null,
    onChanged: suspend () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(initialError) }
    val scope = rememberCoroutineScope()

    fun submit() {
        if (busy) return
        if (password.length < 4) {
            status = "新密码至少 4 位"
            return
        }
        if (password != confirm) {
            status = "两次输入的新密码不一致"
            return
        }
        busy = true
        status = "正在保存…"
        scope.launch {
            try {
                api.changeOwnPassword(password)
                status = null
                onChanged()
            } catch (e: Exception) {
                status = e.message ?: "修改密码失败"
            } finally {
                busy = false
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(GlassColors.PageTop, GlassColors.Bg))),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(46.dp))
            Box(
                Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF65BEFF), GlassColors.Blue, Color(0xFF5559EA)))),
                contentAlignment = Alignment.Center,
            ) {
                GlassIconView(GlassIcon.Lock, Modifier.size(30.dp), tint = Color.White)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                title,
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 27.sp, lineHeight = 31.sp),
                fontWeight = FontWeight.Bold,
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                description,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = GlassColors.InkSoft,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(20.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(23.dp), GlassTone.Frost, elevation = 10.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                LoginField(
                    label = "新密码（至少 4 位）",
                    icon = GlassIcon.Lock,
                    value = password,
                    onValueChange = { password = it },
                    placeholder = "新密码",
                    keyboardType = KeyboardType.Password,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailing = {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    showPassword = !showPassword
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            GlassIconView(
                                if (showPassword) GlassIcon.EyeOff else GlassIcon.Eye,
                                Modifier.size(18.dp),
                                tint = GlassColors.InkFaint,
                            )
                        }
                    },
                )
                LoginDivider()
                LoginField(
                    label = "确认新密码",
                    icon = GlassIcon.Lock,
                    value = confirm,
                    onValueChange = { confirm = it },
                    placeholder = "再输入一次",
                    keyboardType = KeyboardType.Password,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                )
                Spacer(Modifier.height(14.dp))
                GlassButton(
                    onClick = { submit() },
                    enabled = !busy,
                    filled = true,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 14.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("保存中…", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    } else {
                        Text("保存并继续", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            status?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    color = GlassColors.Warn,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun LoginDivider() {
    Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
}

@Composable
private fun LoginField(
    label: String,
    icon: GlassIcon,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    // 部分系统在冷启动/权限弹窗后首次聚焦不主动弹输入法：聚焦后再显式请求一次。
    LaunchedEffect(focused) {
        if (focused) {
            delay(80)
            keyboardController?.show()
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            fontWeight = FontWeight.SemiBold,
            color = if (focused) GlassColors.BlueDeep else GlassColors.InkSoft,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassIconView(icon, Modifier.size(18.dp), tint = GlassColors.InkFaint)
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 26.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            // Initial 阶段监听按下但不消费，让输入框继续负责光标定位；
                            // 重复点击已聚焦但输入法被收起的输入框时也能主动弹出输入法。
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                        color = GlassColors.Placeholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    interactionSource = interaction,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = GlassColors.Ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    cursorBrush = SolidColor(GlassColors.Blue),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    visualTransformation = visualTransformation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onFocusChanged { state ->
                            if (state.isFocused) keyboardController?.show()
                        },
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(4.dp))
                trailing()
            }
        }
    }
}

/* ───────────────────────── 线路选择底部面板 ───────────────────────── */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RouteSheet(
    currentLabel: String,
    currentBase: String,
    forcedPublic: Boolean,
    onAuto: () -> Unit,
    onPublic: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = GlassColors.Sheet,
        scrimColor = GlassColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(GlassColors.Handle))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 26.dp)) {
            Text(
                "线路",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                fontWeight = FontWeight.Bold,
                color = GlassColors.Ink,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "当前：$currentLabel\n$currentBase",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                color = GlassColors.InkSoft,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Spacer(Modifier.height(12.dp))
            RouteOption(
                icon = GlassIcon.Wifi,
                iconTint = GlassColors.OkInk,
                iconBg = GlassColors.GreenSoft,
                title = "自动选路",
                subtitle = "同 Wi-Fi 优先局域网",
                selected = !forcedPublic,
                onClick = onAuto,
            )
            Spacer(Modifier.height(8.dp))
            RouteOption(
                icon = GlassIcon.Globe,
                iconTint = GlassColors.Warn,
                iconBg = GlassColors.OrangeSoft,
                title = "强制公网兜底",
                subtitle = "一直走 Funnel 固定地址",
                selected = forcedPublic,
                onClick = onPublic,
            )
        }
    }
}

@Composable
private fun RouteOption(
    icon: GlassIcon,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(
                if (selected) {
                    Modifier
                        .background(GlassColors.BlueSoft, shape)
                        .border(1.dp, GlassColors.Blue.copy(alpha = 0.42f), shape)
                } else {
                    Modifier.liquidGlass(shape, GlassTone.Frost, elevation = 2.dp)
                }
            )
            .clickable(interactionSource = null, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).background(iconBg, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            GlassIconView(icon, Modifier.size(20.dp), tint = iconTint)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (selected) GlassColors.BlueDeep else GlassColors.Ink,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                color = GlassColors.InkSoft,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (selected) {
            Box(
                Modifier.size(22.dp).background(GlassColors.Blue, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                GlassIconView(GlassIcon.Check, Modifier.size(13.dp), tint = Color.White)
            }
        }
    }
}
