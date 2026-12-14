package com.nanji.comfyworkbench.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanji.comfyworkbench.data.AccountInfo
import com.nanji.comfyworkbench.data.DeviceInfo
import com.nanji.comfyworkbench.data.PromptItem
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.RemoteInfo
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.TokenInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/** 管理页：单页分组 + 行右侧实时摘要 + 就地展开的设备/令牌卡。 */
@Composable
fun AdminRoot(
    api: WorkbenchApi,
    isAdmin: Boolean,
    serverLabel: String,
    onOpenSettings: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    if (!isAdmin) return

    // 缓存优先：管理页第一次进来就有数字，切页签回来也不再转圈
    var devices by remember { mutableStateOf(WorkbenchStore.devices ?: emptyList()) }
    var tokens by remember { mutableStateOf(WorkbenchStore.tokens ?: emptyList()) }
    var templates by remember { mutableStateOf(WorkbenchStore.adminTemplates ?: emptyList()) }
    var runs by remember { mutableStateOf(WorkbenchStore.adminRuns ?: emptyList()) }
    var remote by remember { mutableStateOf(WorkbenchStore.remote) }
    var inviteLink by remember { mutableStateOf(WorkbenchStore.inviteLink) }
    var statusJson by remember { mutableStateOf(WorkbenchStore.status) }
    var prompts by remember { mutableStateOf(WorkbenchStore.prompts ?: emptyList<PromptItem>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(WorkbenchStore.adminAt) }
    var reload by remember { mutableStateOf(0) }
    val listState = WorkbenchStore.adminScroll

    var openDevices by remember { mutableStateOf(false) }
    var openTokens by remember { mutableStateOf(false) }
    var openRemote by remember { mutableStateOf(false) }
    var openAccounts by remember { mutableStateOf(false) }
    var accounts by remember { mutableStateOf<List<AccountInfo>>(emptyList()) }
    var creatingAccount by remember { mutableStateOf(false) }
    var pickingAccount by remember { mutableStateOf<AccountInfo?>(null) }
    var passwordAccount by remember { mutableStateOf<AccountInfo?>(null) }
    var openTemplates by remember { mutableStateOf(false) }

    var picking by remember { mutableStateOf<DeviceInfo?>(null) }
    var rename by remember { mutableStateOf<TemplateInfo?>(null) }
    var renameText by remember { mutableStateOf("") }
    var creatingToken by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<PendingConfirm?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        val force = reload > 0
        if (!force && WorkbenchStore.adminAt > 0 &&
            !WorkbenchStore.isStale(WorkbenchStore.adminAt, WorkbenchStore.TTL_ADMIN)
        ) {
            updatedAt = WorkbenchStore.adminAt
            // 管理缓存里没有提示词库：一次都没拉过时补一次，分组行上的条数才是真的
            if (WorkbenchStore.prompts == null) {
                runCatching { api.prompts() }.onSuccess {
                    prompts = it
                    WorkbenchStore.savePrompts(it)
                }
            }
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            // 5 个接口并发拉，走 Tailscale 时比串行快 3~4 倍
            coroutineScope {
                val devicesDeferred = async { runCatching { api.devices() } }
                val accountsDeferred = async { runCatching { api.accounts() } }
                val tokensDeferred = async { runCatching { api.tokens() } }
                val templatesDeferred = async { runCatching { api.templates().first } }
                val runsDeferred = async { runCatching { api.runs(20) } }
                val remoteDeferred = async { runCatching { api.remote() } }
                val promptsDeferred = async { runCatching { api.prompts() } }

                val d = devicesDeferred.await()
                d.onSuccess { devices = it }.onFailure { error = it.message }
                val t = tokensDeferred.await()
                t.onSuccess { (list, link) -> tokens = list; inviteLink = link }
                    .onFailure { error = it.message }
                templatesDeferred.await().onSuccess { templates = it }
                runsDeferred.await().onSuccess { runs = it }
                remoteDeferred.await().onSuccess { remote = it }
                accountsDeferred.await().onSuccess { accounts = it }
                promptsDeferred.await().onSuccess { prompts = it; WorkbenchStore.savePrompts(it) }

                if (d.isSuccess) {
                    WorkbenchStore.saveAdmin(
                        devices = devices,
                        tokens = tokens,
                        inviteLink = inviteLink,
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

    // PC 的 CPU / GPU / 显存 / 内存：进管理页后每 3 秒刷一次
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { api.status() }.onSuccess {
                WorkbenchStore.status = it
                statusJson = it
            }
            kotlinx.coroutines.delay(3000)
        }
    }

    val pending = devices.count { it.status == "pending" }
    val running = runs.count { it.status == "running" || it.status == "queued" }
    val limitedTokens = tokens.filter { it.quota != null }
    val remaining = limitedTokens.sumOf { (it.quota ?: 0) - it.used }.coerceAtLeast(0)
    val tokenSummary = when {
        tokens.isEmpty() -> "还没有"
        limitedTokens.isEmpty() -> "${tokens.size} 个 · 不限张数"
        else -> "${tokens.size} 个 · 剩 $remaining 张"
    }
    val remoteOn = remote?.status == "running"

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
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

        item { GlassSectionLabel("访问与权限") }

        item {
            AdminRow(
                icon = GlassIcon.Phone,
                title = "账号",
                summary = "${accounts.size} 个 · 管理员 ${accounts.count { it.role == "admin" }}",
                expanded = openAccounts,
                onClick = { openAccounts = !openAccounts },
            )
        }
        if (openAccounts) {
            item {
                GlassButton(onClick = { creatingAccount = true }, filled = true) {
                    GlassIconView(GlassIcon.Plus, Modifier.size(16.dp), tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text("新建账号", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
            items(accounts, key = { it.id }) { a ->
                AccountCard(
                    account = a,
                    onToggleRole = { act { api.updateAccount(a.id, role = if (a.role == "admin") "user" else "admin") } },
                    onToggleDisabled = { act { api.updateAccount(a.id, disabled = !a.disabled) } },
                    onPassword = { passwordAccount = a },
                    onPickTemplates = { pickingAccount = a },
                    onDelete = {
                        confirm = PendingConfirm(
                            title = "删除账号「${a.username}」？",
                            message = "删除后这个账号立刻无法登录；它出的图仍保留在电脑上（只有管理员看得到）。",
                            confirmLabel = "删除",
                        ) { act { api.deleteAccount(a.id) } }
                    },
                )
            }
            if (accounts.isEmpty()) item { GlassHint("还没有账号：点上面「新建账号」给朋友开一个。") }
        }

        item { GlassSectionLabel("内容") }

        item {
            AdminRow(
                icon = GlassIcon.Book,
                title = "提示词库",
                summary = "${prompts.size} 条 · 共享 ${prompts.count { it.shared }}",
                expanded = false,
                onClick = onOpenLibrary,
            )
        }

        item { GlassSectionLabel("发布与运行") }

        item {
            AdminRow(
                icon = GlassIcon.Globe,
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
                icon = GlassIcon.Folder,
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
                        GlassChip(
                            label = "重命名",
                            selected = false,
                            onClick = { rename = tpl; renameText = tpl.name },
                        )
                        Spacer(Modifier.width(8.dp))
                        GlassChip(
                            label = "删除",
                            selected = false,
                            onClick = {
                                confirm = PendingConfirm(
                                    title = "删除这个工作流？",
                                    message = "「${tpl.name}」会从工作台下线（PC 上的 ComfyUI 原文件不动），已生成的图还在图库。",
                                    confirmLabel = "删除",
                                ) { act { api.deleteTemplate(tpl.id) } }
                            },
                        )
                    }
                }
            }
        }

        item { GlassSectionLabel("运行状态") }

        item { PcStatusCard(statusJson) }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "生成队列",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = GlassColors.Ink,
                        )
                        Text(
                            if (runs.isEmpty()) "还没有任务" else "最近 ${runs.size} 条",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.InkSoft,
                        )
                    }
                    Text(
                        if (running > 0) "$running 个在跑" else "空闲",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (running > 0) GlassColors.Info else GlassColors.InkSoft,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        error?.let { item { Text(it, color = GlassColors.Danger, style = MaterialTheme.typography.bodySmall) } }

        item { GlassSectionLabel("本机") }

        item {
            AdminRow(
                icon = GlassIcon.Server,
                title = "服务器与口令",
                summary = serverLabel.removePrefix("http://").removePrefix("https://"),
                expanded = false,
                onClick = onOpenSettings,
            )
        }
    }

    /* ── 弹层 ── */

    picking?.let { device ->
        // 必须是不可变 Set：原地改 MutableSet 不会触发重组，勾选要等下次刷新才显示（旧 bug）
        val selected = remember(device.id) {
            mutableStateOf(device.templates?.toSet() ?: emptySet<String>())
        }
        val all = remember(device.id) { mutableStateOf(device.templates == null) }
        TemplatePickerSheet(
            templates = templates,
            selected = selected.value,
            all = all.value,
            onToggleAll = { on ->
                all.value = on
                if (on) selected.value = emptySet()
            },
            onToggle = { id ->
                selected.value = if (id in selected.value) selected.value - id else selected.value + id
            },
            onDismiss = { picking = null },
            onSave = {
                val allNow = all.value
                val value: List<String>? = if (allNow) null else selected.value.toList()
                picking = null
                // allTemplates=true 时显式发 templates:null，否则后端会当成“没改”
                act { api.updateDevice(device.id, templates = value, allTemplates = allNow) }
            },
        )
    }

    if (creatingToken) {
        CreateTokenSheet(
            linkOpen = inviteLink.isNotBlank(),
            onDismiss = { creatingToken = false },
            onCreate = { token, label, days, images ->
                creatingToken = false
                act { api.createToken(token, label, days, images) }
            },
        )
    }

    rename?.let { tpl ->
        GlassDialogSurface(onDismiss = { rename = null }) {
            Text(
                "重命名模板",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.Ink,
                modifier = Modifier.padding(start = 8.dp, top = 8.dp),
            )
            Spacer(Modifier.height(14.dp))
            GlassTextField(
                value = renameText,
                onValueChange = { renameText = it },
                label = "新名字",
                modifier = Modifier.padding(horizontal = 8.dp),
                placeholder = tpl.name,
                singleLine = true,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            ) {
                Spacer(Modifier.weight(1f))
                GlassButton(onClick = { rename = null }) {
                    Text("取消", color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
                }
                GlassButton(
                    onClick = {
                        val name = renameText.trim()
                        rename = null
                        if (name.isNotBlank()) act { api.renameTemplate(tpl.id, name) }
                    },
                    filled = true,
                ) {
                    Text(
                        "保存",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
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

    BackHandler(enabled = picking != null || creatingToken || rename != null || confirm != null ||
        creatingAccount || passwordAccount != null || pickingAccount != null) {
        picking = null
        creatingToken = false
        rename = null
        confirm = null
        creatingAccount = false
        passwordAccount = null
        pickingAccount = null
    }

    confirm?.let { c ->
        GlassDialog(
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

/** 危险操作前的确认（撤销设备 / 删令牌 / 删模板）。 */
private class PendingConfirm(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val action: () -> Unit,
)


/* ───────────────────────── 账号卡与弹窗（权限完全由账号决定） ───────────────────────── */

@Composable
private fun AccountCard(
    account: AccountInfo,
    onToggleRole: () -> Unit,
    onToggleDisabled: () -> Unit,
    onPassword: () -> Unit,
    onPickTemplates: () -> Unit,
    onDelete: () -> Unit,
) {
    val isAdmin = account.role == "admin"
    val templatesText = when {
        isAdmin -> "全部工作流（管理员）"
        account.templates == null -> "全部工作流"
        account.templates.isEmpty() -> "还没有分配工作流"
        else -> "${account.templates.size} 个工作流"
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassIconTile(icon = GlassIcon.Gear, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    account.username,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = GlassColors.Ink,
                )
                Text(templatesText, style = MaterialTheme.typography.labelSmall, color = GlassColors.InkSoft)
            }
            Badge(if (isAdmin) "管理员" else "普通", if (isAdmin) GlassColors.MintDeep else GlassColors.InkSoft)
            if (account.disabled) {
                Spacer(Modifier.width(6.dp))
                Badge("已禁用", GlassColors.Danger)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            if (!isAdmin) GlassChip("可见工作流", false, onClick = onPickTemplates)
            GlassChip(if (isAdmin) "取消管理员" else "设为管理员", false, onClick = onToggleRole)
            GlassChip("改密码", false, onClick = onPassword)
            GlassChip(if (account.disabled) "启用" else "禁用", false, onClick = onToggleDisabled)
            GlassChip("删除", false, onClick = onDelete)
        }
    }
}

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
    val passwordOk = password.length >= 4
    val problem = when {
        !nameOk && !passwordOk -> "用户名 2~32 位（中英文/数字/_-.），密码至少 4 位"
        !nameOk -> "用户名 2~32 位，只能用中英文、数字、下划线、点和横线"
        !passwordOk -> "密码至少 4 位"
        else -> ""
    }
    GlassDialogSurface(onDismiss = onDismiss) {
        Text(
            "新建账号",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        GlassTextField(
            value = name,
            onValueChange = { name = it },
            label = "用户名",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(10.dp))
        GlassTextField(
            value = password,
            onValueChange = { password = it },
            label = "初始密码（至少 4 位）",
            singleLine = true,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            GlassChip("普通账号", !isAdmin, onClick = { isAdmin = false })
            GlassChip("管理员", isAdmin, onClick = { isAdmin = true })
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (isAdmin) "管理员：看全部工作流和全部图片，能改权限、开账号。"
            else "普通账号：只能看分配给他的工作流、自己出的图和自己的提示词。",
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkFaint,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        if (problem.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                problem,
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkFaint,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            Spacer(Modifier.weight(1f))
            GlassButton(onClick = onDismiss) {
                Text("取消", color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            GlassButton(
                onClick = {
                    if (problem.isNotEmpty()) return@GlassButton
                    onCreate(user, password, if (isAdmin) "admin" else "user")
                },
                enabled = problem.isEmpty(),
                filled = true,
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
    GlassDialogSurface(onDismiss = onDismiss) {
        Text(
            "改「$username」的密码",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "保存后这个账号已登录的设备会立刻掉线，需要用新密码重新登录。",
            style = MaterialTheme.typography.labelSmall,
            color = GlassColors.InkFaint,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        GlassTextField(
            value = password,
            onValueChange = { password = it },
            label = "新密码（至少 4 位）",
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            ),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            Spacer(Modifier.weight(1f))
            GlassButton(onClick = onDismiss) {
                Text("取消", color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
            }
            GlassButton(
                onClick = { if (password.length >= 4) onSave(password) },
                filled = true,
            ) {
                Text("保存", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(4.dp))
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
    // 绿色渐变不再是死色块：走统一玻璃材质（薄荷实心玻璃），高光/描边/阴影都跟着全局走。
    Box(
        Modifier
            .fillMaxWidth()
            .liquidGlass(RoundedCornerShape(26.dp), GlassTone.Mint, elevation = 10.dp)
            .padding(18.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.86f)),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (online) "公网试用已开启" else "仅供本机 / 局域网使用",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                RefreshChip(loading = loading, onClick = onRefresh, onDark = true)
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
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun HeroStat(value: String, label: String) {
    Column {
        Text(
            value,
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(label, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
    }
}

/* ───────────────────────── 分组 / 行 ───────────────────────── */

@Composable
private fun AdminRow(
    icon: GlassIcon,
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
            GlassIconTile(icon = icon, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = GlassColors.Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (warn) GlassColors.Warn else GlassColors.InkFaint,
            )
            Spacer(Modifier.width(6.dp))
            GlassChevron(down = expanded)
        }
    }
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
            Box(Modifier.size(40.dp).liquidGlass(CircleShape, GlassTone.Mint, elevation = 2.dp), contentAlignment = Alignment.Center) {
                Text(
                    device.name.trim().take(1).ifBlank { "?" },
                    color = Color.White,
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
                        color = GlassColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (device.admin) {
                        Spacer(Modifier.width(6.dp))
                        Badge("管理员", GlassColors.Mint)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(
                        device.addr.takeIf { it.isNotBlank() } ?: "局域网/本机",
                        device.templates?.let { "${it.size} 个可见工作流" } ?: "全部工作流",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Badge(if (approved) "已授权" else "待确认", if (approved) GlassColors.Ok else GlassColors.Warn)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!approved) {
                GlassChip(label = "允许", selected = true, onClick = onApprove, leadingIcon = GlassIcon.Check)
                GlassChip(label = "拒绝", selected = false, onClick = onReject, leadingIcon = GlassIcon.Close)
            } else {
                GlassChip(label = "撤销", selected = false, onClick = onRevoke)
                GlassChip(
                    label = if (device.admin) "取消管理员" else "设为管理员",
                    selected = device.admin,
                    onClick = onToggleAdmin,
                )
            }
            GlassChip(label = "可见工作流", selected = false, onClick = onPickTemplates, leadingIcon = GlassIcon.Folder)
        }
    }
}

/** 状态徽标：玻璃胶囊 + 状态色文字（不再用老式的淡底色块）。 */
@Composable
private fun Badge(text: String, color: Color) {
    Box(
        Modifier
            .liquidGlass(RoundedCornerShape(50), GlassTone.Clear, elevation = 0.dp)
            .padding(horizontal = 9.dp, vertical = 3.dp),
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
                    color = GlassColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (token.label.isNotBlank()) {
                    Text(
                        token.token,
                        style = MaterialTheme.typography.bodySmall,
                        color = GlassColors.InkSoft,
                        maxLines = 1,
                    )
                } else {
                    Text(
                        "未填备注",
                        style = MaterialTheme.typography.bodySmall,
                        color = GlassColors.InkSoft,
                    )
                }
            }
            Badge(
                when {
                    token.expired -> "已过期"
                    token.exhausted -> "已用完"
                    token.deviceId != null -> "使用中"
                    else -> "未领用"
                },
                when {
                    token.expired || token.exhausted -> GlassColors.Danger
                    token.deviceId != null -> GlassColors.Ok
                    else -> GlassColors.InkFaint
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
                    .background(GlassColors.Mint.copy(alpha = 0.16f)),
            ) {
                if (fraction > 0f) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (fraction >= 1f) GlassColors.Danger else GlassColors.Mint),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                quota?.let { "${token.used}/$it 张" } ?: "不限张数",
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassChip(
                label = "复制邀请",
                selected = false,
                onClick = {
                    clipboard.setText(
                        AnnotatedString(
                            "${inviteLink.ifBlank { "（公网未开启）" }}/workbench\n令牌：${token.token}",
                        )
                    )
                },
                leadingIcon = GlassIcon.Copy,
            )
            if (token.deviceId != null) GlassChip(label = "重置", selected = false, onClick = onReset)
            if (token.used > 0) GlassChip(label = "清零", selected = false, onClick = onClear)
            GlassChip(label = "删除", selected = false, onClick = onDelete)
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
    var provider by remember(info?.provider) {
        mutableStateOf(info?.provider?.takeIf { it.isNotBlank() } ?: "tailscale")
    }
    val clipboard = LocalClipboardManager.current
    val status = info?.status.orEmpty()

    GlassCard(Modifier.fillMaxWidth()) {
        Text("线路", style = MaterialTheme.typography.labelMedium, color = GlassColors.InkSoft)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("tailscale" to "Funnel", "cloudflare" to "Cloudflare", "localhost-run" to "localhost.run", "auto" to "自动")
                .forEach { (value, label) ->
                    GlassChip(
                        label = label,
                        selected = provider == value,
                        role = Role.RadioButton,
                        onClick = { provider = value },
                    )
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
            color = if (status == "error") GlassColors.Danger else GlassColors.InkSoft,
        )
        if (status == "running" && !info?.url.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            GlassChip(
                label = "复制地址",
                selected = false,
                onClick = { clipboard.setText(AnnotatedString(info?.url.orEmpty())) },
                leadingIcon = GlassIcon.Link,
            )
        }
        info?.enableUrl?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                "Funnel 未开启，先去后台启用：$it",
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.Warn,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassButton(onClick = { onStart(provider) }, filled = true) {
                Text("开启", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            GlassButton(onClick = onStop) {
                Text("关闭", color = GlassColors.InkSoft)
            }
        }
    }
}

/* ───────────────────────── 底部面板外壳 ───────────────────────── */

/** 统一底部面板：浅薄荷底、28dp 圆角、一条 38×4 的半透明抓握条。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdminSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFFF3FAF6),
        scrimColor = Color(0x66001810),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                Box(
                    Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x33000000)),
                )
            }
        },
        content = content,
    )
}

/* ───────────────────────── 新建令牌 ───────────────────────── */

@Composable
private fun CreateTokenSheet(
    linkOpen: Boolean,
    onDismiss: () -> Unit,
    onCreate: (token: String, label: String, days: Int?, images: Int?) -> Unit,
) {
    var token by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("") }
    var images by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    AdminSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(
                "新建邀请令牌",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "填了有效期/张数才是试用：过期或张数用完会自动停。",
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
            )
            if (!linkOpen) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "公网试用还没开：令牌要绑定当前公网地址，先去「公网试用」开一条线路再建。",
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.Warn,
                )
            }
            Spacer(Modifier.height(14.dp))
            GlassTextField(
                value = token,
                onValueChange = { token = it; localError = null },
                label = "令牌（3~60 个字符）",
                placeholder = "留空自动生成",
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            GlassTextField(
                value = label,
                onValueChange = { label = it },
                label = "备注（给谁用）",
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassTextField(
                    value = days,
                    onValueChange = { days = it.filter(Char::isDigit) },
                    label = "有效天数",
                    modifier = Modifier.weight(1f),
                    placeholder = "空=永久",
                    singleLine = true,
                )
                GlassTextField(
                    value = images,
                    onValueChange = { images = it.filter(Char::isDigit) },
                    label = "张数上限",
                    modifier = Modifier.weight(1f),
                    placeholder = "空=不限",
                    singleLine = true,
                )
            }
            localError?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = GlassColors.Danger)
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(
                    onClick = {
                        val name = token.trim().ifBlank {
                            // 后端要求令牌 3~60 字符（不认空），这里补一个随机可读名
                            "wb" + UUID.randomUUID().toString().replace("-", "").take(6)
                        }
                        when {
                            name.length < 3 -> localError = "令牌至少 3 个字符"
                            name.length > 60 -> localError = "令牌最多 60 个字符"
                            name.any { it.isWhitespace() } -> localError = "令牌里不能有空格"
                            else -> onCreate(name, label.trim(), days.toIntOrNull(), images.toIntOrNull())
                        }
                    },
                    enabled = linkOpen,
                    filled = true,
                ) {
                    Text("创建", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                GlassButton(onClick = onDismiss) {
                    Text("取消", color = GlassColors.InkSoft)
                }
            }
        }
    }
}

/* ───────────────────────── 可见工作流 ───────────────────────── */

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
    AdminSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text(
                "可见工作流",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (all) "全部工作流可见（含以后新发布的）" else "已选 ${selected.size} / ${templates.size} 个",
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkSoft,
            )
            Spacer(Modifier.height(10.dp))
            // 整行可点：点“全部”就切到全部模式；点具体某个工作流会自动从“全部”切到单独选择
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onToggleAll(!all) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            ) {
                GlassCheckbox(checked = all, onCheckedChange = { onToggleAll(it) })
                Text("全部（新发布的自动可见）", style = MaterialTheme.typography.bodyMedium, color = GlassColors.Ink)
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
                                // 从“全部”切到单选时，先关掉全部，再选中这一项
                                if (all) {
                                    onToggleAll(false)
                                    onToggle(tpl.id)
                                } else {
                                    onToggle(tpl.id)
                                }
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        GlassCheckbox(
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
                            color = GlassColors.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(onClick = onDismiss) {
                    Text("取消", color = GlassColors.InkSoft)
                }
                GlassButton(onClick = onSave, filled = true) {
                    Text("保存", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/* ───────────────────────── 电脑占用（CPU / GPU / 显存 / 内存） ───────────────────────── */

@Composable
private fun PcStatusCard(status: JSONObject?) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "电脑占用",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = GlassColors.Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (status == null) "读取中…" else "每 3 秒刷新",
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkFaint,
            )
        }

        if (status == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "正在读取电脑的 CPU / 显卡 / 内存占用…",
                style = MaterialTheme.typography.bodySmall,
                color = GlassColors.InkSoft,
            )
            return@GlassCard
        }

        val load = status.optJSONObject("load")
        val gpu = load?.optJSONObject("gpu")
        val ram = load?.optJSONObject("ram")
        val cpu = load?.optDouble("cpu", -1.0)?.takeIf { it >= 0 }
        val gpuUtil = gpu?.optInt("util", -1)?.takeIf { it >= 0 }
        val gpuTemp = gpu?.optInt("temp", -1)?.takeIf { it >= 0 }
        val vramUsed = gpu?.optLong("mem_used", 0) ?: 0
        val vramTotal = gpu?.optLong("mem_total", 0) ?: 0
        val ramUsed = ram?.optLong("used", 0) ?: 0
        val ramTotal = ram?.optLong("total", 0) ?: 0
        val ramPct = ram?.optDouble("percent", -1.0)?.takeIf { it >= 0 }

        Spacer(Modifier.height(10.dp))
        MetricBar(
            label = "显卡",
            value = buildString {
                append(gpuUtil?.let { "$it%" } ?: "—")
                if (gpuTemp != null) append(" · ${gpuTemp}°C")
            },
            fraction = (gpuUtil ?: 0) / 100f,
            color = GlassColors.MintDeep,
            sub = if (vramTotal > 0) "显存 ${gbText(vramUsed)} / ${gbText(vramTotal)}" else null,
            subFraction = if (vramTotal > 0) vramUsed.toFloat() / vramTotal else null,
            subColor = GlassColors.Cyan,
        )
        Spacer(Modifier.height(10.dp))
        MetricBar(
            label = "CPU",
            value = cpu?.let { "${it.toInt()}%" } ?: "—",
            fraction = (cpu?.toFloat() ?: 0f) / 100f,
            color = GlassColors.Info,
        )
        Spacer(Modifier.height(10.dp))
        MetricBar(
            label = "内存",
            value = ramPct?.let { "${it.toInt()}%" } ?: "—",
            fraction = (ramPct?.toFloat() ?: 0f) / 100f,
            color = GlassColors.Warn,
            sub = if (ramTotal > 0) "${gbText(ramUsed)} / ${gbText(ramTotal)}" else null,
            subFraction = if (ramTotal > 0) ramUsed.toFloat() / ramTotal else null,
            subColor = GlassColors.Peach,
        )

        val disk = status.optJSONObject("disk")
        val diskFree = disk?.optLong("free", 0) ?: 0
        val diskTotal = disk?.optLong("total", 0) ?: 0
        if (diskTotal > 0) {
            Spacer(Modifier.height(8.dp))
            Text(
                "磁盘剩余 ${gbText(diskFree)} / ${gbText(diskTotal)}",
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkSoft,
            )
        }
        val queue = status.optJSONObject("queue")
        if (queue != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                "队列：运行 ${queue.optInt("running")} · 排队 ${queue.optInt("pending")}",
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.InkSoft,
            )
        }
    }
}

@Composable
private fun MetricBar(
    label: String,
    value: String,
    fraction: Float,
    color: Color,
    sub: String? = null,
    subFraction: Float? = null,
    subColor: Color = GlassColors.Mint,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = GlassColors.InkSoft, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(5.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(GlassColors.Mint.copy(alpha = 0.16f)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(color),
            )
        }
        if (sub != null) {
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sub, style = MaterialTheme.typography.labelSmall, color = GlassColors.InkSoft, modifier = Modifier.weight(1f))
            }
            if (subFraction != null) {
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(GlassColors.Cyan.copy(alpha = 0.14f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(subFraction.coerceIn(0f, 1f))
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(subColor),
                    )
                }
            }
        }
    }
}

private fun gbText(bytes: Long): String {
    if (bytes <= 0) return "—"
    return String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
}
