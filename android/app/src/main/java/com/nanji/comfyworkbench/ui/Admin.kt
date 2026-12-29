package com.nanji.comfyworkbench.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.AccountInfo
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.RemoteInfo
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 方案 B 的管理中心（二级页面，从「我的」进入）：
 * 工作站状态四宫格 + 账号/权限 + 公网与发布 + 本机诊断。
 * 只走账号体系与当前接口；旧的设备授权 / 邀请令牌入口已全部移除。
 */
@Composable
fun AdminRoot(
    api: WorkbenchApi,
    isAdmin: Boolean,
    currentUsername: String = "",
    adminUrl: String = "",
    onBack: () -> Unit = {},
) {
    if (!isAdmin) return

    var accounts by remember { mutableStateOf<List<AccountInfo>>(emptyList()) }
    var templates by remember {
        mutableStateOf(WorkbenchStore.adminTemplates ?: WorkbenchStore.templates ?: emptyList())
    }
    var runs by remember { mutableStateOf(WorkbenchStore.adminRuns ?: WorkbenchStore.queue ?: emptyList()) }
    var remote by remember { mutableStateOf(WorkbenchStore.remote) }
    var statusJson by remember { mutableStateOf(WorkbenchStore.status) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(WorkbenchStore.adminAt) }
    var reload by remember { mutableStateOf(0) }
    val listState = WorkbenchStore.adminScroll

    var manageAccounts by remember { mutableStateOf(false) }
    var openTemplates by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<TemplateInfo?>(null) }
    var renameText by remember { mutableStateOf("") }
    var creatingAccount by remember { mutableStateOf(false) }
    var pickingAccount by remember { mutableStateOf<AccountInfo?>(null) }
    var passwordAccount by remember { mutableStateOf<AccountInfo?>(null) }
    var confirm by remember { mutableStateOf<PendingConfirm?>(null) }
    var remoteProvider by remember { mutableStateOf(remote?.provider?.takeIf { it.isNotBlank() } ?: "tailscale") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(remote?.provider) {
        val p = remote?.provider?.takeIf { it.isNotBlank() }
        if (p != null) remoteProvider = p
    }

    LaunchedEffect(reload) {
        val ticket = WorkbenchStore.beginLoad("admin", "admin")
        val force = reload > 0
        error = null
        val cacheFresh = !WorkbenchStore.isStale(WorkbenchStore.adminAt, WorkbenchStore.TTL_ADMIN)
        if (!force && cacheFresh) {
            updatedAt = WorkbenchStore.adminAt
            // 账号列表不落盘，每次进管理中心都轻量拉一次，保证会话数/权限是实时的
            runCatching { api.accounts() }.onSuccess { if (WorkbenchStore.acceptLoad(ticket)) accounts = it }
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            coroutineScope {
                val accountsDeferred = async { runCatching { api.accounts() } }
                val templatesDeferred = async { runCatching { api.templates().first } }
                val runsDeferred = async { runCatching { api.runs(20) } }
                val remoteDeferred = async { runCatching { api.remote() } }

                val accountsResult = accountsDeferred.await()
                val templatesResult = templatesDeferred.await()
                val runsResult = runsDeferred.await()
                val remoteResult = remoteDeferred.await()
                if (WorkbenchStore.acceptLoad(ticket)) {
                    accountsResult.onSuccess { accounts = it }.onFailure { error = it.message }
                    templatesResult.onSuccess { templates = it }.onFailure { error = it.message }
                    runsResult.onSuccess { runs = it }
                    remoteResult.onSuccess { remote = it }
                    WorkbenchStore.saveAdmin(
                        templates = templates,
                        runs = runs,
                        remote = remote,
                    )
                    updatedAt = WorkbenchStore.adminAt
                }
            }
        } finally {
            loading = false
        }
    }

    val adminForeground = rememberAppForeground()
    LaunchedEffect(Unit) {
        while (true) {
            if (adminForeground.value) {
                val ticket = WorkbenchStore.beginLoad("admin", "status")
                runCatching { api.status() }.onSuccess {
                    if (WorkbenchStore.acceptLoad(ticket)) {
                        WorkbenchStore.status = it
                        statusJson = it
                    }
                }
            }
            kotlinx.coroutines.delay(3000)
        }
    }

    fun act(message: String? = null, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                reload += 1
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "操作失败"
                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            }
        }
    }

    BackHandler(enabled = manageAccounts) { manageAccounts = false }

    Box(Modifier.fillMaxSize()) {
        if (manageAccounts) {
            AccountManager(
                api = api,
                accounts = accounts,
                templates = templates,
                currentUsername = currentUsername,
                loading = loading,
                error = error,
                onBack = { manageAccounts = false },
                onRetry = { reload += 1 },
                onCreate = { creatingAccount = true },
                onPassword = { passwordAccount = it },
                onPickTemplates = { pickingAccount = it },
                onLogoutAll = {
                    confirm = PendingConfirm(
                        title = "让其它所有会话下线？",
                        message = "其它设备会退出登录。",
                        confirmLabel = "全部下线",
                    ) { act("已让其它会话下线") { api.adminLogoutAll() } }
                },
                onToggleRole = { a ->
                    if (a.role == "admin") {
                        confirm = PendingConfirm(
                            title = "取消「${a.username}」的管理员权限？",
                            message = "取消后该账号将失去管理中心和账号管理权限。",
                            confirmLabel = "取消管理员",
                        ) { act { api.updateAccount(a.id, role = "user") } }
                    } else {
                        act("已设为管理员") { api.updateAccount(a.id, role = "admin") }
                    }
                },
                onToggleDisabled = { a ->
                    if (a.disabled) {
                        act("已启用账号") { api.updateAccount(a.id, disabled = false) }
                    } else {
                        confirm = PendingConfirm(
                            title = "禁用账号「${a.username}」？",
                            message = "禁用后该账号及其会话会立即退出登录，图片与数据保留。",
                            confirmLabel = "禁用",
                        ) { act { api.updateAccount(a.id, disabled = true) } }
                    }
                },
                onKick = { a ->
                    confirm = PendingConfirm(
                        title = "让「${a.username}」全部下线？",
                        message = "该账号所有设备会退出登录。",
                        confirmLabel = "踢下线",
                    ) { act { api.logoutAccount(a.id) } }
                },
                onDelete = { a ->
                    confirm = PendingConfirm(
                        title = "删除账号「${a.username}」？",
                        message = "删除后无法登录，图片保留。",
                        confirmLabel = "删除",
                    ) { act { api.deleteAccount(a.id) } }
                },
            )
        } else {
            AdminCenter(
                api = api,
                accounts = accounts,
                templates = templates,
                runs = runs,
                remote = remote,
                statusJson = statusJson,
                remoteProvider = remoteProvider,
                loading = loading,
                updatedAt = updatedAt,
                error = error,
                openTemplates = openTemplates,
                onToggleTemplates = { openTemplates = !openTemplates },
                onToggleRemoteProvider = { remoteProvider = it },
                onRemoteToggle = { on ->
                    confirm = PendingConfirm(
                        title = if (on) "开启公网试用？" else "关闭公网试用？",
                        message = if (on) {
                            "会把当前工作台通过隧道暴露到公网地址，建议仅临时开启并在用完后关闭。"
                        } else {
                            "关闭后，公网地址将无法访问工作台；已连接设备会断开。"
                        },
                        confirmLabel = if (on) "开启公网试用" else "关闭公网试用",
                    ) {
                        if (on) act("已开启公网试用") { api.remoteStart(remoteProvider) }
                        else act("已关闭公网试用") { api.remoteStop() }
                    }
                },
                onApplyRemoteProvider = {
                    act("已切换公网线路") { api.remoteStart(remoteProvider) }
                },
                onCopyRemote = {
                    clipboard.setText(AnnotatedString(remote?.url.orEmpty()))
                    Toast.makeText(context, "已复制公网地址", Toast.LENGTH_SHORT).show()
                },
                onOpenRemote = {
                    val url = remote?.url.orEmpty().trim()
                    val uri = runCatching { Uri.parse(url) }.getOrNull()
                    val activeProvider = remote?.provider?.takeIf { it.isNotBlank() } ?: remoteProvider
                    val host = uri?.host.orEmpty().trim().lowercase().trimEnd('.')
                    if (uri != null &&
                        uri.scheme.equals("https", ignoreCase = true) &&
                        uri.userInfo == null &&
                        allowedRemoteHost(host, activeProvider)
                    ) {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure {
                            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
                        }
                    } else if (url.isNotBlank()) {
                        Toast.makeText(context, "只允许打开当前隧道服务商的 HTTPS 地址", Toast.LENGTH_SHORT).show()
                    }
                },
                onRenameTemplate = { tpl ->
                    rename = tpl
                    renameText = tpl.name
                },
                onDeleteTemplate = { tpl ->
                    confirm = PendingConfirm(
                        title = "删除这个工作流？",
                        message = "只从工作台下线，电脑上的原文件不变。",
                        confirmLabel = "删除",
                    ) { act { api.deleteTemplate(tpl.id); WorkbenchStore.templateDeleted(tpl.id) } }
                },
                onOpenAccounts = { manageAccounts = true },
                onOpenAdminPage = {
                    val url = adminUrl.trim().trimEnd('/') + "/workbench/admin"
                    val uri = runCatching { Uri.parse(url) }.getOrNull()
                    if (uri != null && (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true))) {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure {
                            Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(context, "还没有可用的访问地址", Toast.LENGTH_SHORT).show()
                    }
                },
                onRefresh = { if (!loading) reload += 1 },
                onBack = onBack,
            )
        }
    }

    /* ── 弹层 ── */

    rename?.let { tpl ->
        WbDialogSurface(onDismiss = { rename = null }) {
            Text(
                "重命名模板",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = WbColors.Ink,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
            Spacer(Modifier.height(14.dp))
            WbTextField(
                value = renameText,
                onValueChange = { renameText = it },
                label = "新名字",
                placeholder = tpl.name,
                singleLine = true,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            ) {
                Spacer(Modifier.weight(1f))
                WbButton(onClick = { rename = null }, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                    Text("取消", color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
                }
                WbButton(
                    onClick = {
                        val name = renameText.trim()
                        rename = null
                        if (name.isNotBlank()) act {
                            api.renameTemplate(tpl.id, name)
                            WorkbenchStore.templateRenamed(tpl.id, name)
                        }
                    },
                    filled = true,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text("保存", color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    if (creatingAccount) {
        CreateAccountDialog(
            onDismiss = { creatingAccount = false },
            onCreate = { name, pass, role ->
                creatingAccount = false
                act { api.createAccount(name, pass, role) }
            },
        )
    }

    passwordAccount?.let { account ->
        PasswordDialog(
            username = account.username,
            onDismiss = { passwordAccount = null },
            onSave = { pwd ->
                passwordAccount = null
                act { api.updateAccount(account.id, password = pwd) }
            },
        )
    }

    pickingAccount?.let { account ->
        var all by remember(account.id) { mutableStateOf(account.templates == null) }
        var selected by remember(account.id) { mutableStateOf((account.templates ?: emptyList()).toSet()) }
        TemplatePickerSheet(
            templates = templates,
            selected = selected,
            all = all,
            onToggleAll = { on ->
                all = on
                if (on) selected = emptySet()
            },
            onToggle = { id -> selected = if (id in selected) selected - id else selected + id },
            onDismiss = { pickingAccount = null },
            onSave = {
                val picked = selected.toList()
                val allNow = all || (templates.isNotEmpty() && picked.size == templates.size)
                pickingAccount = null
                act { api.updateAccount(account.id, templates = if (allNow) null else picked, allTemplates = allNow) }
            },
        )
    }

    confirm?.let { c ->
        WbDialog(
            title = c.title,
            message = c.message,
            confirmLabel = c.confirmLabel,
            onConfirm = {
                confirm = null
                c.action()
            },
            onDismiss = { confirm = null },
            danger = true,
        )
    }
}

private class PendingConfirm(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val action: () -> Unit,
)

/* ───────────────────────── 管理中心主页 ───────────────────────── */

@Composable
private fun AdminCenter(
    api: WorkbenchApi,
    accounts: List<AccountInfo>,
    templates: List<TemplateInfo>,
    runs: List<QueueRun>,
    remote: RemoteInfo?,
    statusJson: JSONObject?,
    remoteProvider: String,
    loading: Boolean,
    updatedAt: Long,
    error: String?,
    openTemplates: Boolean,
    onToggleTemplates: () -> Unit,
    onToggleRemoteProvider: (String) -> Unit,
    onRemoteToggle: (Boolean) -> Unit,
    onApplyRemoteProvider: () -> Unit,
    onCopyRemote: () -> Unit,
    onOpenRemote: () -> Unit,
    onRenameTemplate: (TemplateInfo) -> Unit,
    onDeleteTemplate: (TemplateInfo) -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenAdminPage: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val running = runs.count { it.status == "running" || it.status == "queued" }

    Column(Modifier.fillMaxSize()) {
        IosNavBar(
            title = "管理中心",
            backLabel = "我的",
            onBack = onBack,
            trailing = {
                NavTextButton(
                    text = if (loading) "刷新中…" else "刷新",
                    enabled = !loading,
                    onClick = onRefresh,
                )
            },
        )
        LazyColumn(
            state = WorkbenchStore.adminScroll,
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            item(key = "admin-health") {
                AdminHealthCard(statusJson, updatedAt)
            }

            item(key = "admin-section-access") { AdminSectionLabel("账号与权限") }
            item(key = "admin-access-group") {
                SettingsGroup {
                    SettingsRow(
                        icon = WbIcon.Users,
                        title = "账号管理",
                        trailing = {
                            Text(
                                "${accounts.size} 个 · ${accounts.count { it.role == "admin" }} 管理员",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                color = WbColors.InkFaint,
                                maxLines = 1,
                            )
                        },
                        onClick = onOpenAccounts,
                    )
                }
            }

            item(key = "admin-section-publish") { AdminSectionLabel("公网与发布") }
            item(key = "admin-publish-group") {
                SettingsGroup {
                    RemoteRow(
                        remote = remote,
                        onToggle = onRemoteToggle,
                    )
                    RemoteDetail(
                        remote = remote,
                        provider = remoteProvider,
                        onPickProvider = onToggleRemoteProvider,
                        onApplyProvider = onApplyRemoteProvider,
                        onCopy = onCopyRemote,
                        onOpen = onOpenRemote,
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = WbIcon.Folder,
                        title = "模板管理",
                        iconTint = WbColors.BlueDeep,
                        iconBg = WbColors.BlueSoft,
                        showChevron = false,
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "${templates.size} 个工作流",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    color = WbColors.InkFaint,
                                    maxLines = 1,
                                )
                                WbChevron(
                                    Modifier.size(16.dp),
                                    down = openTemplates,
                                )
                            }
                        },
                        onClick = onToggleTemplates,
                    )
                }
            }
            if (openTemplates) {
                item(key = "admin-template-list") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .background(WbColors.Surface, RoundedCornerShape(20.dp))
                            .border(1.dp, WbColors.Line.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                            .padding(vertical = 2.dp),
                    ) {
                        templates.forEachIndexed { index, tpl ->
                            if (index > 0) SettingsDivider(startIndent = 14.dp)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        tpl.name,
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                        fontWeight = FontWeight.SemiBold,
                                        color = WbColors.Ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${tpl.paramCount} 个参数 · ${formatTime(tpl.updatedAt)}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        color = WbColors.InkSoft,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                MiniButton("重命名", onClick = { onRenameTemplate(tpl) })
                                Spacer(Modifier.width(5.dp))
                                MiniButton(
                                    "删除",
                                    color = WbColors.DangerInk,
                                    background = WbColors.RedSoft,
                                    onClick = { onDeleteTemplate(tpl) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "admin-section-pc") { AdminSectionLabel("电脑管理页") }
            item(key = "admin-pc-note") {
                SettingsGroup {
                    SettingsRow(
                        icon = WbIcon.Globe,
                        title = "在浏览器打开管理页",
                        subtitle = "备份恢复、磁盘清理、日志、提示词主题补全在电脑管理页完成",
                        onClick = onOpenAdminPage,
                    )
                }
            }

            error?.let { message ->
                item(key = "admin-error") {
                    Text(
                        message,
                        color = WbColors.Danger,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        modifier = Modifier.padding(top = 12.dp, start = 4.dp, end = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp, letterSpacing = 0.4.sp),
        fontWeight = FontWeight.Bold,
        color = WbColors.InkSoft,
        modifier = Modifier.padding(start = 3.dp, top = 18.dp, bottom = 7.dp),
    )
}

@Composable
private fun AdminHealthCard(status: JSONObject?, updatedAt: Long) {
    val load = status?.optJSONObject("load")
    val gpu = load?.optJSONObject("gpu")
    val ram = load?.optJSONObject("ram")
    val cpu = load?.optDouble("cpu", -1.0)?.takeIf { it >= 0 }
    val gpuUtil = gpu?.optInt("util", -1)?.takeIf { it >= 0 }
    val gpuTemp = gpu?.optInt("temp", -1)?.takeIf { it >= 0 }
    val vramUsed = gpu?.optLong("mem_used", 0) ?: 0
    val vramTotal = gpu?.optLong("mem_total", 0) ?: 0
    val vramPct = if (vramTotal > 0) (vramUsed * 100.0 / vramTotal).toInt() else null
    val ramUsed = ram?.optLong("used", 0) ?: 0
    val ramTotal = ram?.optLong("total", 0) ?: 0
    val ramPct = ram?.optDouble("percent", -1.0)?.takeIf { it >= 0 }

    WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "工作站运行状态",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                modifier = Modifier.weight(1f),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.dp).background(if (status == null) WbColors.InkFaint else WbColors.Blue, CircleShape))
                Text(
                    if (status == null) "读取中…"
                    else buildString {
                        append("运行正常")
                        if (updatedAt > 0) append(" · ${formatClock(updatedAt)} 更新")
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = if (status == null) WbColors.InkSoft else WbColors.BlueDeep,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(13.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HealthMetric(
                icon = WbIcon.Cpu,
                label = "GPU",
                value = gpuUtil?.let { "$it%" } ?: "—",
                suffix = gpuTemp?.let { "$it°C" } ?: "",
                fraction = (gpuUtil ?: 0) / 100f,
                barColor = WbColors.Blue,
                modifier = Modifier.weight(1f),
            )
            HealthMetric(
                icon = WbIcon.Bolt,
                label = "显存",
                value = if (vramTotal > 0) gbText(vramUsed) else "—",
                suffix = if (vramTotal > 0) "/ ${gbText(vramTotal)}${vramPct?.let { "  $it%" } ?: ""}" else "",
                fraction = if (vramTotal > 0) vramUsed.toFloat() / vramTotal else 0f,
                barColor = WbColors.Blue,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HealthMetric(
                icon = WbIcon.Server,
                label = "CPU",
                value = cpu?.let { "${it.toInt()}%" } ?: "—",
                suffix = if (cpu != null) "正常" else "",
                fraction = (cpu?.toFloat() ?: 0f) / 100f,
                barColor = WbColors.Blue,
                modifier = Modifier.weight(1f),
            )
            HealthMetric(
                icon = WbIcon.Drive,
                label = "内存",
                value = ramPct?.let { "${it.toInt()}%" } ?: "—",
                suffix = if (ramTotal > 0) "${gbText(ramUsed)} / ${gbText(ramTotal)}" else "",
                fraction = (ramPct?.toFloat() ?: 0f) / 100f,
                barColor = WbColors.Warn,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HealthMetric(
    icon: WbIcon,
    label: String,
    value: String,
    suffix: String,
    fraction: Float,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .background(WbColors.Surface2, RoundedCornerShape(14.dp))
            .padding(11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            WbIconView(icon, Modifier.size(12.dp), tint = WbColors.InkSoft)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.InkSoft,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (suffix.isNotBlank()) {
                Spacer(Modifier.width(4.dp))
                Text(
                    suffix,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(WbColors.Track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(barColor),
            )
        }
    }
}

@Composable
private fun RemoteRow(
    remote: RemoteInfo?,
    onToggle: (Boolean) -> Unit,
) {
    val status = remote?.status.orEmpty()
    val on = status == "running" || status == "starting"
    val summary = when (status) {
        "running" -> "${remote?.provider?.ifBlank { "tailscale" }?.let { providerLabel(it) } ?: "公网线路"} · 固定 HTTPS 地址"
        "starting" -> "正在建立隧道…"
        "error" -> "失败：${remote?.error.orEmpty().take(30)}"
        else -> "已关闭 · 打开后可从公网访问"
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).background(WbColors.OrangeSoft, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(WbIcon.Globe, Modifier.size(18.dp), tint = WbColors.Warn)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "公网试用",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.Ink,
                maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = if (status == "error") WbColors.Danger else WbColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        WbSwitch(checked = on, onCheckedChange = onToggle)
    }
}

private fun providerLabel(value: String): String = when (value) {
    "tailscale" -> "Tailscale Funnel"
    "cloudflare" -> "Cloudflare Tunnel"
    "localhost-run" -> "localhost.run"
    "auto" -> "自动线路"
    else -> value
}

/** 只允许打开当前隧道服务商的 HTTPS 域名，防恶意服务端把管理员导到任意站点。 */
private fun allowedRemoteHost(host: String, provider: String): Boolean {
    if (host.isBlank()) return false
    return when (provider.trim().lowercase()) {
        "tailscale" -> host.endsWith(".ts.net")
        "cloudflare" -> host.endsWith(".trycloudflare.com")
        "localhost-run", "localhost.run" -> host.endsWith(".lhr.life")
        else -> false
    }
}

@Composable
private fun RemoteDetail(
    remote: RemoteInfo?,
    provider: String,
    onPickProvider: (String) -> Unit,
    onApplyProvider: () -> Unit,
    onCopy: () -> Unit,
    onOpen: () -> Unit,
) {
    val status = remote?.status.orEmpty()
    val running = status == "running"
    Column(Modifier.fillMaxWidth().padding(start = 13.dp, end = 13.dp, bottom = 12.dp)) {
        if (running && !remote?.url.isNullOrBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(WbColors.Surface2, RoundedCornerShape(13.dp))
                    .padding(start = 11.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    remote?.url.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                RemoteIconAction(WbIcon.Copy, "复制公网地址", onCopy)
                Spacer(Modifier.width(5.dp))
                RemoteIconAction(WbIcon.Globe, "打开公网地址", onOpen)
            }
            Spacer(Modifier.height(9.dp))
        }
        if (status == "error") {
            Text(
                "开启失败：${remote?.error.orEmpty()}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.Danger,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        val enableUrl = remote?.enableUrl.orEmpty()
        if (enableUrl.isNotBlank() && !running) {
            Text(
                "需要先去后台启用 Funnel：$enableUrl",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.Warn,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "线路",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.InkSoft,
            )
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "tailscale" to "Funnel",
                    "cloudflare" to "Cloudflare",
                    "localhost-run" to "localhost.run",
                    "auto" to "自动",
                ).forEach { (value, label) ->
                    ChoicePill(
                        label = label,
                        selected = provider == value,
                        onClick = { onPickProvider(value) },
                        modifier = Modifier.height(38.dp),
                    )
                }
            }
            if (running && remote?.provider?.isNotBlank() == true && remote?.provider != provider) {
                Spacer(Modifier.width(6.dp))
                MiniButton(
                    "切换",
                    onClick = onApplyProvider,
                    color = WbColors.BlueDeep,
                    background = WbColors.BlueSoft,
                )
            }
        }
    }
}

@Composable
private fun RemoteIconAction(icon: WbIcon, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(WbColors.Surface)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        WbIconView(icon, Modifier.size(18.dp), tint = WbColors.InkSoft)
    }
}

/* ───────────────────────── 账号管理页 ───────────────────────── */

@Composable
private fun AccountManager(
    api: WorkbenchApi,
    accounts: List<AccountInfo>,
    templates: List<TemplateInfo>,
    currentUsername: String,
    loading: Boolean,
    error: String?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onCreate: () -> Unit,
    onPassword: (AccountInfo) -> Unit,
    onPickTemplates: (AccountInfo) -> Unit,
    onLogoutAll: () -> Unit,
    onToggleRole: (AccountInfo) -> Unit,
    onToggleDisabled: (AccountInfo) -> Unit,
    onKick: (AccountInfo) -> Unit,
    onDelete: (AccountInfo) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        IosNavBar(
            title = "账号",
            backLabel = "管理",
            onBack = onBack,
            trailing = {
                NavTextButton("全部下线", onClick = onLogoutAll)
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        ) {
            WbButton(
                onClick = onCreate,
                filled = true,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 13.dp),
            ) {
                WbIconView(WbIcon.Plus, Modifier.size(16.dp), tint = Color.White)
                Spacer(Modifier.width(6.dp))
                Text("新建账号", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            Spacer(Modifier.height(10.dp))
            if (loading && accounts.isEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(3) { WbSkeletonCard(height = 128.dp) }
                }
            }
            accounts.forEach { account ->
                AccountCard(
                    account = account,
                    templates = templates,
                    isCurrent = account.username.equals(currentUsername, ignoreCase = true),
                    onPickTemplates = { onPickTemplates(account) },
                    onPassword = { onPassword(account) },
                    onKick = { onKick(account) },
                    onToggleRole = { onToggleRole(account) },
                    onToggleDisabled = { onToggleDisabled(account) },
                    onDelete = { onDelete(account) },
                )
                Spacer(Modifier.height(10.dp))
            }
            if (accounts.isEmpty() && !loading && error == null) {
                EmptyState(
                    icon = WbIcon.Users,
                    title = "还没有账号",
                    actionLabel = "新建账号",
                    onAction = onCreate,
                )
            }
            error?.let {
                Spacer(Modifier.height(4.dp))
                WbCard(Modifier.fillMaxWidth(), onClick = onRetry, contentPadding = PaddingValues(13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WbIconView(WbIcon.Info, Modifier.size(16.dp), tint = WbColors.Danger)
                        Text(
                            it,
                            color = WbColors.Danger,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "重试",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.Blue,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountCard(
    account: AccountInfo,
    templates: List<TemplateInfo>,
    isCurrent: Boolean,
    onPickTemplates: () -> Unit,
    onPassword: () -> Unit,
    onKick: () -> Unit,
    onToggleRole: () -> Unit,
    onToggleDisabled: () -> Unit,
    onDelete: () -> Unit,
) {
    val isAdmin = account.role == "admin"
    val visibleText = when {
        isAdmin -> "全部 ${templates.size} 个工作流"
        account.templates == null -> "全部工作流"
        account.templates.isEmpty() -> "0 个工作流"
        else -> {
            val names = account.templates.map { id -> templates.firstOrNull { it.id == id }?.name ?: id }
            "可见 ${names.size} 个工作流（${names.take(2).joinToString("、")}${if (names.size > 2) "…" else ""}）"
        }
    }
    WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            GradientAvatar(account.username, size = 42.dp, corner = 14.dp, guest = !isAdmin)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        account.username,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    IosPill(
                        if (isAdmin) "管理员" else "普通账号",
                        if (isAdmin) WbColors.BlueDeep else WbColors.InkSoft,
                        if (isAdmin) WbColors.BlueSoft else WbColors.Fill,
                    )
                    if (isCurrent) IosPill("当前账号", WbColors.BlueDeep, WbColors.BlueSoft)
                    if (account.disabled) IosPill("已禁用", WbColors.DangerInk, WbColors.RedSoft)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "$visibleText · ${account.sessions} 个会话",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    color = WbColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AccountAction(
                label = "可见工作流",
                primaryBlue = true,
                enabled = !isAdmin,
                modifier = Modifier.weight(1f),
                onClick = onPickTemplates,
            )
            AccountAction("改密码", modifier = Modifier.weight(1f), onClick = onPassword)
            AccountAction("踢下线", modifier = Modifier.weight(1f), onClick = onKick)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AccountAction(
                if (isAdmin) "取消管理员" else "设为管理员",
                modifier = Modifier.weight(1f),
                onClick = onToggleRole,
            )
            AccountAction(
                if (account.disabled) "启用" else "禁用",
                modifier = Modifier.weight(1f),
                onClick = onToggleDisabled,
            )
            AccountAction(
                "删除",
                danger = true,
                modifier = Modifier.weight(1f),
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun AccountAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primaryBlue: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(
                when {
                    danger -> WbColors.RedSoft
                    primaryBlue -> WbColors.BlueSoft
                    else -> WbColors.Surface2
                }
            )
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = when {
                !enabled -> WbColors.InkFaint.copy(alpha = 0.55f)
                danger -> WbColors.DangerInk
                primaryBlue -> WbColors.BlueDeep
                else -> WbColors.TextStrong
            },
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 弹窗 / 选择器 ───────────────────────── */

@Composable
private fun CreateAccountDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String, String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var isAdmin by remember { mutableStateOf(false) }
    val user = name.trim()
    val nameOk = Regex("^[A-Za-z0-9_.\\-\\u4e00-\\u9fa5]{2,32}$").matches(user)
    val passwordOk = password.length >= 8
    val problem = when {
        !nameOk && !passwordOk -> "用户名 2~32 位（中英文/数字/_-.），密码至少 8 位"
        !nameOk -> "用户名 2~32 位，只能用中英文、数字、下划线、点和横线"
        !passwordOk -> "密码至少 8 位"
        else -> ""
    }
    WbDialogSurface(onDismiss = onDismiss) {
        Text(
            "新建账号",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        WbTextField(
            value = name,
            onValueChange = { name = it },
            label = "用户名",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        WbTextField(
            value = password,
            onValueChange = { password = it },
            label = "初始密码（至少 8 位）",
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = KeyboardType.Password,
            ),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 4.dp),
        ) {
            ChoicePill("普通账号", selected = !isAdmin, onClick = { isAdmin = false })
            ChoicePill("管理员", selected = isAdmin, onClick = { isAdmin = true })
        }
        if (problem.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                problem,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.Warn,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        ) {
            Spacer(Modifier.weight(1f))
            WbButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                Text("取消", color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            WbButton(
                onClick = {
                    if (problem.isNotEmpty()) return@WbButton
                    onCreate(user, password, if (isAdmin) "admin" else "user")
                },
                enabled = problem.isEmpty(),
                filled = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("创建", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun PasswordDialog(
    username: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    WbDialogSurface(onDismiss = onDismiss) {
        Text(
            "改「$username」的密码",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "保存后该账号需用新密码重新登录。",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
            color = WbColors.InkFaint,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        WbTextField(
            value = password,
            onValueChange = { password = it },
            label = "新密码（至少 8 位）",
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = KeyboardType.Password,
            ),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        ) {
            Spacer(Modifier.weight(1f))
            WbButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                Text("取消", color = WbColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            WbButton(
                onClick = { if (password.length >= 8) onSave(password) },
                filled = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("保存", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(4.dp))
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
        containerColor = WbColors.Sheet,
        scrimColor = WbColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(WbColors.Handle))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 22.dp)) {
            Text(
                "可见工作流",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (all) "全部工作流" else "已选 ${selected.size} / ${templates.size} 个",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkSoft,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onToggleAll(!all) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            ) {
                WbCheckbox(checked = all, onCheckedChange = { onToggleAll(it) })
                Text("全部", style = MaterialTheme.typography.bodyMedium, color = WbColors.Ink)
            }
            Spacer(Modifier.height(4.dp))
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(templates, key = { it.id }) { tpl ->
                    val checked = all || tpl.id in selected
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                if (all) {
                                    onToggleAll(false)
                                    onToggle(tpl.id)
                                } else {
                                    onToggle(tpl.id)
                                }
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        WbCheckbox(
                            checked = checked,
                            onCheckedChange = { on ->
                                if (all) {
                                    onToggleAll(false)
                                    if (on) onToggle(tpl.id)
                                } else {
                                    onToggle(tpl.id)
                                }
                            },
                        )
                        Text(
                            tpl.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = WbColors.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Spacer(Modifier.weight(1f))
                WbButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                    Text("取消", color = WbColors.InkSoft)
                }
                WbButton(
                    onClick = onSave,
                    filled = true,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text("保存", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun gbText(bytes: Long): String {
    if (bytes <= 0) return "—"
    return String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
}
