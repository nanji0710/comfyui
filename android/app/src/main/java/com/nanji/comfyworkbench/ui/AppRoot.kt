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
import androidx.compose.runtime.CompositionLocalProvider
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
import com.kyant.backdrop.backdrops.layerBackdrop
import com.nanji.comfyworkbench.BuildConfig
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.ApkDownloadManager
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.InstallOutcome
import com.nanji.comfyworkbench.data.LocalNetworkPermission
import com.nanji.comfyworkbench.data.LoginResult
import com.nanji.comfyworkbench.data.Me
import com.nanji.comfyworkbench.WorkbenchApp
import com.nanji.comfyworkbench.data.NotificationNav
import com.nanji.comfyworkbench.data.RunInfo
import com.nanji.comfyworkbench.data.QueueRun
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

private enum class Tab(val label: String, val icon: WbIcon) {
    Create("创作", WbIcon.Sparkles),
    Gallery("作品", WbIcon.Image),
    Tasks("任务", WbIcon.List),
    Profile("我的", WbIcon.User),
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
    var pendingResultRunId by remember { mutableStateOf<String?>(null) }
    var capsuleCollapsed by remember { mutableStateOf(false) }
    var liveLatency by remember { mutableStateOf(-1L) }
    var routeVersion by remember { mutableStateOf(0) }
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var updateDownload by remember { mutableStateOf(UpdateDownloadState()) }
    var accountSwitchSerial by remember { mutableStateOf(0) }
    var navRetryTick by remember { mutableStateOf(0) }
    var downloadSerial by remember { mutableStateOf(0) }
    var downloadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var autoCheckUpdate by remember { mutableStateOf(settings.autoCheckUpdate) }
    var updateAutoChecked by remember { mutableStateOf(false) }
    val updateDownloader = remember { ApkDownloadManager(context) }
    val appForeground = rememberAppForeground()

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
                        val sameVersion = previousInfo?.versionName == info.versionName &&
                            previousInfo?.versionCode == info.versionCode &&
                            previousInfo?.apkSha256 == info.apkSha256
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
                    // 检查失败不能抹掉已有更新/下载目标；保留可安装状态并提示本次检查失败。
                    if (previousInfo != null) {
                        updateState = UpdateUiState.Available(previousInfo, checkedAt)
                        updateDownload = updateDownload.copy(error = updateCheckErrorMessage(error))
                    } else {
                        updateState = UpdateUiState.Failed(updateCheckErrorMessage(error), checkedAt)
                    }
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
            val result = updateDownloader.download(info.apkDownloadUrl, fileName, info.apkSha256) { progress ->
                if (serial == downloadSerial && updateDownload.running && updateDownload.fileName == fileName) {
                    updateDownload = updateDownload.copy(progress = progress)
                }
            }
            if (serial != downloadSerial) return@launch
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
        WorkbenchStore.rememberLastTemplate(id)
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
            if (!appForeground.value) {
                delay(2000)
                continue
            }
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
            if (!ok) {
                val sessionCode = runCatching { api.sessionStatus() }.getOrNull()
                if (sessionCode == 401 || sessionCode == 403) {
                    if (epoch == WorkbenchStore.epoch) {
                        dropSession("登录已过期，或已在其他设备登录/被停用，请重新登录")
                    }
                    return@LaunchedEffect
                }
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
        // 首屏数据由 HomeScreen 统一拉取（模板/词库/图库/队列），这里不再重复预取，
        // 避免冷启动瞬间对 Tailscale/局域网同时发两套相同请求。
        // 注意：登录前不要在启动阶段自动拉起 Tailscale；同 Wi-Fi 下应该走局域网。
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
    LaunchedEffect(navRunId) { navRetryTick = 0 }
    LaunchedEffect(navRunId, navRetryTick, pairGate, routeResolved, passwordChangeRequired) {
        if (pairGate || passwordChangeRequired || !routeResolved || navRunId.isNullOrBlank()) return@LaunchedEffect
        val target = navRunId.orEmpty()
        var info: RunInfo? = null
        var lastFailure: Exception? = null
        for (attempt in 0 until 3) {
            try {
                info = api.run(target)
                break
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
                val code = (e as? ApiException)?.code
                if (code == 404 || code == 403) break
                if (attempt < 2) kotlinx.coroutines.delay(800L * (attempt + 1))
            }
        }
        if (info == null) {
            val code = (lastFailure as? ApiException)?.code
            if (code == 404 || code == 403) {
                NotificationNav.consume()
                resetNavigation()
                tab = Tab.Tasks
            } else if (navRetryTick < 3) {
                // 暂态网络失败保留待跳转 id 并退避重试，不强行切走用户当前页面。
                kotlinx.coroutines.delay(1500L * (navRetryTick + 1))
                navRetryTick += 1
            } else {
                NotificationNav.consume()
                error = "读取任务失败：${lastFailure?.message ?: "网络错误"}"
            }
            return@LaunchedEffect
        }
        val loaded = info ?: return@LaunchedEffect
        val active = loaded.status == "queued" || loaded.status == "running"
        if (active && loaded.templateId.isNotBlank()) {
            val started = if (loaded.createdAt > 0) (loaded.createdAt * 1000).toLong() else System.currentTimeMillis()
            WorkbenchStore.saveActiveRun(loaded.id, loaded.templateId, started, "")
            var templateDetail: TemplateDetail? = null
            for (attempt in 0 until 2) {
                try {
                    templateDetail = api.template(loaded.templateId)
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (attempt == 0) kotlinx.coroutines.delay(600L)
                }
            }
            if (templateDetail != null) {
                WorkbenchStore.saveDetail(templateDetail)
                detail = templateDetail
                tab = Tab.Create
                subStack = emptyList()
                NotificationNav.consume()
                return@LaunchedEffect
            }
        }
        resetNavigation()
        tab = if (loaded.status == "done") Tab.Gallery else Tab.Tasks
        NotificationNav.consume()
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
            description = "首次登录需要先修改初始密码（至少 8 位），保存后继续使用当前会话。",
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
    // V3 全局生成胶囊：跨主 Tab 的活跃任务提示 + 完成后短暂「查看」提示。
    val capsuleRuns = monitorSnapshot?.runs ?: WorkbenchStore.queue.orEmpty()
    var dismissedCapsuleIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastActiveCapsuleIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var completedCapsuleRun by remember { mutableStateOf<QueueRun?>(null) }
    val activeCapsuleRuns = capsuleRuns.filter { it.isActive && it.id !in dismissedCapsuleIds }
    val activeCapsuleRun = activeCapsuleRuns.firstOrNull()
    LaunchedEffect(capsuleRuns.map { it.id to it.status }) {
        val activeIds = capsuleRuns.filter { it.isActive }.map { it.id }.toSet()
        val justFinished = capsuleRuns.firstOrNull {
            it.id in lastActiveCapsuleIds && it.id !in activeIds && !it.isActive
        }
        if (justFinished != null && completedCapsuleRun == null) completedCapsuleRun = justFinished
        lastActiveCapsuleIds = activeIds
    }
    LaunchedEffect(completedCapsuleRun?.id) {
        val done = completedCapsuleRun ?: return@LaunchedEffect
        delay(8000)
        if (completedCapsuleRun?.id == done.id) completedCapsuleRun = null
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
    val pageBackdrop = rememberWbBackdrop()

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawPageBackdrop() },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .layerBackdrop(pageBackdrop),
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
                pendingResultRunId = pendingResultRunId,
                onPendingResultHandled = { pendingResultRunId = null },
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
                    onOpenConnection = { push(SubPage.Connection) },
                    onOpenXhhFeed = { push(SubPage.XhhFeed) },
                    refreshKey = routeVersion * 31 + subStack.hashCode(),
                )
                Tab.Gallery -> GalleryScreen(
                    api = api,
                    onGoCreate = { tab = Tab.Create },
                    onSelectingChange = { gallerySelecting = it },
                    onOpenTemplate = { id, name -> openTemplateRef(id, name) },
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
                        val token = settings.tokenFor(name)
                        if (token.isNullOrBlank()) {
                            GenerationIslandService.stop(context)
                            RunMonitor.reset()
                            isAdmin = false
                            accountRole = ""
                            subStack = emptyList()
                            settings.savedUsername = name
                            settings.sessionToken = ""
                            WorkbenchStore.clear()
                            passwordChangeRequired = false
                            pairGate = true
                        } else {
                            val serial = ++accountSwitchSerial
                            val epoch = WorkbenchStore.epoch
                            scope.launch {
                                val result = try {
                                    Result.success(api.meWithToken(token))
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                                if (serial != accountSwitchSerial || epoch != WorkbenchStore.epoch) return@launch
                                result.onSuccess { me ->
                                    GenerationIslandService.stop(context)
                                    RunMonitor.reset()
                                    isAdmin = false
                                    accountRole = ""
                                    settings.sessionToken = token
                                    settings.savedUsername = name
                                    WorkbenchStore.clear()
                                    WorkbenchStore.setServer(settings.cacheKey())
                                    passwordChangeRequired = false
                                    subStack = emptyList()
                                    resetNavigation()
                                    applyMe(me)
                                    refreshRouteState()
                                }.onFailure { err ->
                                    if (err is ApiException && (err.code == 401 || err.code == 403)) {
                                        settings.forgetAccount(name)
                                    }
                                    // 校验失败时保持当前账号与缓存完全不变。
                                    error = "切换账号失败：${err.message ?: "网络错误"}"
                                    refreshRouteState()
                                }
                            }
                        }
                    },
                    onAddAccount = {
                        GenerationIslandService.stop(context)
                        RunMonitor.reset()
                        isAdmin = false
                        accountRole = ""
                        resetNavigation()
                        pairGate = true
                    },
                    onLogout = {
                        GenerationIslandService.stop(context)
                        RunMonitor.reset()
                        isAdmin = false
                        accountRole = ""
                        val session = settings.sessionToken
                        val logoutBase = Endpoints.activeBase(settings)
                        // 用应用级作用域发送登出请求，页面销毁/立即跳转不能取消它，避免服务端会话继续有效 30 天。
                        val logoutScope = (context.applicationContext as? WorkbenchApp)?.appScope
                        if (logoutScope != null) {
                            logoutScope.launch { runCatching { api.logout(session, logoutBase) } }
                        } else {
                            scope.launch { runCatching { api.logout(session, logoutBase) } }
                        }
                        settings.forgetAccount(settings.savedUsername)
                        settings.sessionToken = ""
                        WorkbenchStore.clear()
                        WorkbenchStore.setServer(settings.cacheKey())
                        passwordChangeRequired = false
                        resetNavigation()
                        pairGate = true
                    },
                    refreshKey = routeVersion * 31 + subStack.hashCode(),
                )
            }
        }
        }

        // 二级页面覆盖层：底下主页面保持组合，返回时滚动/表单状态不丢
        subStack.lastOrNull()?.let { page ->
            Box(Modifier.fillMaxSize().background(WbColors.Bg)) {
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
                        adminUrl = Endpoints.displayBase(settings),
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
                        onOpenTemplate = { id, name ->
                            subStack = emptyList()
                            openTemplateRef(id, name)
                        },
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
                            // 主地址变化时 Settings 已清空旧凭据与证书 pin：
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
                    .height(116.dp)
                    .drawBehind {
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.58f to WbColors.Bg.copy(alpha = 0.55f),
                                1f to WbColors.Bg,
                            )
                        )
                    },
            )
            CompositionLocalProvider(LocalWbBackdrop provides pageBackdrop) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .hideWhenImeVisible(imeInsets)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 8.dp),
                ) {
                    val taskBadge = when {
                        activeCapsuleRuns.isNotEmpty() -> WbColors.Danger
                        completedCapsuleRun != null && completedCapsuleRun?.id !in dismissedCapsuleIds -> WbColors.Ok
                        else -> null
                    }
                    WbBottomBar(
                        items = tabs.map { tabItem ->
                            WbTab(tabItem.icon, tabItem.label, if (tabItem == Tab.Tasks) taskBadge else null)
                        },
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
        }

        val capsuleRun = activeCapsuleRun ?: completedCapsuleRun?.takeIf { it.id !in dismissedCapsuleIds }
        LaunchedEffect(capsuleRun?.id) { capsuleCollapsed = false }
        if (detail == null && subStack.isEmpty() && capsuleRun != null) {
            CompositionLocalProvider(LocalWbBackdrop provides pageBackdrop) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .hideWhenImeVisible(imeInsets)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 86.dp),
                    contentAlignment = if (capsuleCollapsed) Alignment.CenterEnd else Alignment.Center,
                ) {
                    GenerationCapsule(
                        run = capsuleRun,
                        elapsedSeconds = (System.currentTimeMillis() / 1000L - capsuleRun.createdAt.toLong()).coerceAtLeast(0L),
                        activeCount = if (capsuleRun.isActive) activeCapsuleRuns.size else 1,
                        collapsed = capsuleCollapsed,
                        onCollapse = { capsuleCollapsed = true },
                        onExpand = { capsuleCollapsed = false },
                        onClick = {
                            if (capsuleRun.isActive) {
                                val tid = capsuleRun.templateId
                                if (tid.isBlank()) {
                                    closeDetail()
                                    subStack = emptyList()
                                    tab = Tab.Tasks
                                } else {
                                    val started = (capsuleRun.createdAt * 1000.0).toLong()
                                        .takeIf { it > 0L } ?: System.currentTimeMillis()
                                    WorkbenchStore.saveActiveRun(capsuleRun.id, tid, started, "")
                                    openTemplate(tid)
                                }
                            } else {
                                val tid = capsuleRun.templateId
                                completedCapsuleRun = null
                                if (tid.isNotBlank()) {
                                    pendingResultRunId = capsuleRun.id
                                    openTemplate(tid)
                                } else {
                                    closeDetail()
                                    subStack = emptyList()
                                    tab = Tab.Tasks
                                }
                            }
                        },
                        onDismiss = {
                            if (capsuleRun.isActive) {
                                dismissedCapsuleIds = dismissedCapsuleIds + capsuleRun.id
                            } else {
                                completedCapsuleRun = null
                            }
                        },
                    )
                }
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
                    WbChip(hint, false, onClick = {})
                }
            }
        }
    }

    error?.let { message ->
        WbDialog(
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
