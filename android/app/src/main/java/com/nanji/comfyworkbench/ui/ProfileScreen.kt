package com.nanji.comfyworkbench.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.BuildConfig
import com.nanji.comfyworkbench.data.CrashLog
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.LocalNetworkPermission
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.Notifications
import com.nanji.comfyworkbench.data.Tailscale
import com.nanji.comfyworkbench.data.UrlPolicy
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import org.json.JSONObject

/**
 * 方案 B 的「我的」页：账号卡 + 管理中心入口（管理员）/公网提示 + 资源/连接/账号分组。
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
internal fun ProfileScreen(
    api: WorkbenchApi,
    settings: Settings,
    isAdmin: Boolean,
    accountIsAdmin: Boolean = isAdmin,
    permissionRevision: Int = 0,
    routeLabel: String,
    routeBase: String,
    liveLatency: Long,
    onOpenRoute: () -> Unit,
    onOpenPrompts: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenAdmin: () -> Unit,
    onOpenConnection: () -> Unit,
    onOpenUpdate: () -> Unit,
    updateAvailableVersion: String? = null,
    onSwitchAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onLogout: () -> Unit,
    refreshKey: Int = 0,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localNetPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        LocalNetworkPermission.notifyChanged()
        if (!granted) LocalNetworkPermission.openSettings(context)
    }
    val notifyForeground = rememberAppForeground()
    var notifyGranted by remember { mutableStateOf(Notifications.canNotify(context)) }
    fun openNotificationSettings() {
        runCatching {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
            } else {
                Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.parse("package:${context.packageName}"))
            }
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    val notifyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notifyGranted = Notifications.canNotify(context)
        if (!granted) openNotificationSettings()
    }
    LaunchedEffect(notifyForeground.value) {
        if (notifyForeground.value) notifyGranted = Notifications.canNotify(context)
    }
    var statusJson by remember { mutableStateOf(WorkbenchStore.status) }
    var promptCount by remember { mutableStateOf(WorkbenchStore.prompts?.size ?: 0) }
    var galleryCount by remember {
        mutableStateOf(WorkbenchStore.gallery?.sumOf { it.images.size } ?: 0)
    }
    val profileCacheRevision by WorkbenchStore.cacheRevision.collectAsState()
    LaunchedEffect(profileCacheRevision) {
        if (promptCount == 0) promptCount = WorkbenchStore.prompts?.size ?: 0
        if (galleryCount == 0) {
            galleryCount = WorkbenchStore.gallery?.flatMap { it.images }?.distinctBy { favKey(it) }?.size ?: 0
        }
    }
    var vpnOn by remember { mutableStateOf(Tailscale.isVpnActive(context)) }
    var showSwitch by remember { mutableStateOf(false) }
    var switchAccounts by remember { mutableStateOf<List<Triple<String, String, String>>?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    var showThemeSheet by remember { mutableStateOf(false) }
    var themeMode by remember { mutableStateOf(ThemeState.mode) }
    var cacheSizeText by remember { mutableStateOf("…") }
    var clearingCache by remember { mutableStateOf(false) }
    val username = settings.savedUsername

    LaunchedEffect(Unit) {
        cacheSizeText = formatBytes(withContext(Dispatchers.IO) {
            runCatching { context.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L)
        })
    }

    LaunchedEffect(isAdmin, refreshKey, permissionRevision) {
        if (isAdmin) {
            val ticket = WorkbenchStore.beginLoad("profile", "status")
            runCatching { api.status() }.onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) {
                    WorkbenchStore.status = it
                    statusJson = it
                }
            }
        }
        if (WorkbenchStore.prompts == null || WorkbenchStore.isStale(WorkbenchStore.promptsAt, WorkbenchStore.TTL_PROMPTS)) {
            val ticket = WorkbenchStore.beginLoad("profile", "prompts")
            runCatching { api.prompts() }.onSuccess { list ->
                if (WorkbenchStore.acceptLoad(ticket)) {
                    WorkbenchStore.savePrompts(list)
                    promptCount = list.size
                }
            }
        } else {
            promptCount = WorkbenchStore.prompts?.size ?: 0
        }
        if (WorkbenchStore.gallery == null || WorkbenchStore.isStale(WorkbenchStore.galleryAt, WorkbenchStore.TTL_GALLERY)) {
            val ticket = WorkbenchStore.beginLoad("profile", "gallery")
            runCatching { api.gallery(GALLERY_FETCH_LIMIT) }.onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) {
                    WorkbenchStore.saveGallery(it, WorkbenchStore.favorites)
                    galleryCount = it.flatMap { run -> run.images }.distinctBy { favKey(it) }.size
                }
            }
        } else {
            galleryCount = WorkbenchStore.gallery.orEmpty().flatMap { it.images }.distinctBy { favKey(it) }.size
        }
    }

    val profileForeground = rememberAppForeground()
    LaunchedEffect(Unit) {
        while (true) {
            if (profileForeground.value) {
                vpnOn = Tailscale.isVpnActive(context)
                delay(2000)
            } else {
                delay(5000)
            }
        }
    }

    val load = statusJson?.optJSONObject("load")
    val gpu = load?.optJSONObject("gpu")
    val gpuUtil = gpu?.optInt("util", -1)?.takeIf { it >= 0 }
    val gpuTemp = gpu?.optInt("temp", -1)?.takeIf { it >= 0 }
    val gpuText = when {
        gpuUtil == null -> "—"
        gpuTemp != null -> "$gpuUtil% · ${gpuTemp}°C"
        else -> "$gpuUtil%"
    }
    val runningCount = WorkbenchStore.queue.orEmpty().count { it.status == "running" || it.status == "queued" }
    val templateCount = WorkbenchStore.templates?.size ?: 0
    val host = routeBase.removePrefix("http://").removePrefix("https://")
    val adminAccount = isAdmin || accountIsAdmin
    val permissionMissing = LocalNetworkPermission.isRequired(context) && !LocalNetworkPermission.isGranted(context)
    val accountSubtitle = if (adminAccount) "管理员" else "普通账号"

    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 112.dp),
        ) {
            LargeHead(title = "我的")

            // 账号卡
            Row(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(25.dp), GlassTone.Frost, elevation = 5.dp)
                    .padding(17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GradientAvatar(username, size = 58.dp, corner = 19.dp, guest = !adminAccount)
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        username.ifBlank { "未登录" },
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, letterSpacing = (-0.4).sp),
                        fontWeight = FontWeight.Bold,
                        color = GlassColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        accountSubtitle,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = if (adminAccount && !isAdmin) GlassColors.WarnInk else GlassColors.InkSoft,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(GlassColors.Fill)
                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                            switchAccounts = null
                            showSwitch = true
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "切换账号",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = GlassColors.TextStrong,
                        maxLines = 1,
                    )
                }
            }

            if (isAdmin) {
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .padding(top = 11.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(23.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF131D44), Color(0xFF103E91), GlassColors.Blue)
                            )
                        )
                        .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpenAdmin)
                        .padding(15.dp),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(31.dp)
                                    .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassIconView(GlassIcon.Shield, Modifier.size(17.dp), tint = Color.White)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "管理中心",
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                Modifier
                                    .size(31.dp)
                                    .background(Color.White.copy(alpha = 0.92f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassIconView(GlassIcon.ChevronRight, Modifier.size(17.dp), tint = Color(0xFF0E438F))
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            AdminStat(gpuText, "GPU")
                            AdminStat("$runningCount 个", "运行中")
                            AdminStat("$templateCount 个", "工作流")
                        }
                    }
                }
            }
            if (permissionMissing) {
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .padding(top = 11.dp)
                        .fillMaxWidth()
                        .background(GlassColors.OrangeSoft, RoundedCornerShape(18.dp))
                        .border(1.dp, GlassColors.Warn.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                        .padding(13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "需要允许「本地网络」权限",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Bold,
                            color = GlassColors.WarnInk,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "未授权时无法访问局域网。",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                            color = GlassColors.WarnInk,
                        )
                    }
                    MiniButton(
                        label = "允许本地网络",
                        color = GlassColors.WarnInk,
                        background = GlassColors.Surface.copy(alpha = 0.62f),
                        onClick = {
                            localNetPermissionLauncher.launch(LocalNetworkPermission.PERMISSION)
                        },
                    )
                }
            }

            ProfileSectionLabel("资源")
            SettingsGroup(Modifier.padding(horizontal = 16.dp)) {
                SettingsRow(
                    icon = GlassIcon.Book,
                    title = "提示词库",
                    iconTint = GlassColors.Purple,
                    iconBg = GlassColors.PurpleSoft,
                    onClick = onOpenPrompts,
                    trailing = {
                        Text(
                            "$promptCount 条",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = GlassColors.InkFaint,
                        )
                    },
                )
                SettingsDivider()
                SettingsRow(
                    icon = GlassIcon.Image,
                    title = "我的作品",
                    iconTint = GlassColors.Blue,
                    iconBg = GlassColors.BlueSoft,
                    onClick = onOpenGallery,
                    trailing = {
                        Text(
                            "$galleryCount 张",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = GlassColors.InkFaint,
                        )
                    },
                )
                SettingsDivider()
                SettingsRow(
                    icon = GlassIcon.Trash,
                    title = "清除图片缓存",
                    subtitle = "已缓存 $cacheSizeText",
                    iconTint = GlassColors.Warn,
                    iconBg = GlassColors.OrangeSoft,
                    onClick = {
                        if (!clearingCache) {
                            clearingCache = true
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        context.imageLoader.memoryCache?.clear()
                                        context.imageLoader.diskCache?.clear()
                                    }
                                }
                                cacheSizeText = formatBytes(withContext(Dispatchers.IO) {
                                    runCatching { context.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L)
                                })
                                clearingCache = false
                                Toast.makeText(context, "图片缓存已清除", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    trailing = {
                        if (clearingCache) {
                            Text("清理中…", style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), color = GlassColors.InkFaint)
                        }
                    },
                )
            }

            ProfileSectionLabel("外观")
            SettingsGroup(Modifier.padding(horizontal = 16.dp)) {
                SettingsRow(
                    icon = GlassIcon.Image,
                    title = "主题",
                    subtitle = "跟随系统 / 浅色 / 深色",
                    iconTint = GlassColors.Purple,
                    iconBg = GlassColors.PurpleSoft,
                    onClick = { showThemeSheet = true },
                    trailing = {
                        Text(
                            when (themeMode) {
                                "light" -> "浅色"
                                "dark" -> "深色"
                                else -> "跟随系统"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = GlassColors.InkFaint,
                        )
                    },
                )
            }

            ProfileSectionLabel("连接")
            SettingsGroup(Modifier.padding(horizontal = 16.dp)) {
                SettingsRow(
                    icon = GlassIcon.Wifi,
                    title = "线路与连接",
                    subtitle = "$routeLabel · $host",
                    iconTint = GlassColors.OkInk,
                    iconBg = GlassColors.GreenSoft,
                    onClick = onOpenRoute,
                    trailing = {
                        Text(
                            if (liveLatency >= 0) "${liveLatency}ms" else "--",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = if (liveLatency >= 800) GlassColors.Warn else GlassColors.InkFaint,
                        )
                    },
                )
                SettingsDivider()
                SettingsRow(
                    icon = GlassIcon.Globe,
                    title = "Tailscale",
                    iconTint = GlassColors.Blue,
                    iconBg = GlassColors.BlueSoft,
                    onClick = {
                        if (Tailscale.isInstalled(context)) {
                            Tailscale.open(context)
                        } else {
                            Toast.makeText(context, "本机未安装 Tailscale", Toast.LENGTH_SHORT).show()
                        }
                    },
                    trailing = {
                        IosPill(
                            if (vpnOn) "已连接" else "未连接",
                            if (vpnOn) GlassColors.OkInk else GlassColors.InkSoft,
                            if (vpnOn) GlassColors.GreenSoft else GlassColors.Fill,
                        )
                    },
                )
                SettingsDivider()
                SettingsRow(
                    icon = GlassIcon.Info,
                    title = "生成完成通知",
                    subtitle = if (notifyGranted) "已开启" else "未授权，后台完成时不会提醒",
                    iconTint = GlassColors.Warn,
                    iconBg = GlassColors.OrangeSoft,
                    onClick = {
                        if (notifyGranted) {
                            openNotificationSettings()
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifyPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            openNotificationSettings()
                        }
                    },
                    trailing = {
                        IosPill(
                            if (notifyGranted) "已开启" else "去开启",
                            if (notifyGranted) GlassColors.OkInk else GlassColors.WarnInk,
                            if (notifyGranted) GlassColors.GreenSoft else GlassColors.OrangeSoft,
                        )
                    },
                )
                SettingsDivider()
                SettingsRow(
                    icon = GlassIcon.Terminal,
                    title = "运行诊断",
                    iconTint = GlassColors.InkSoft,
                    iconBg = GlassColors.Fill,
                    onClick = onOpenConnection,
                )
            }

            ProfileSectionLabel("账号")
            SettingsGroup(Modifier.padding(horizontal = 16.dp)) {
                SettingsRow(
                    icon = GlassIcon.Power,
                    title = "全部下线",
                    subtitle = "保留本机登录",
                    iconTint = GlassColors.InkSoft,
                    iconBg = GlassColors.Fill,
                    onClick = {
                        scope.launch {
                            runCatching { api.logoutAll() }
                                .onSuccess { n ->
                                    Toast.makeText(context, "已让其它设备下线（$n 个会话）", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { Toast.makeText(context, "全部下线失败：${it.message}", Toast.LENGTH_LONG).show() }
                        }
                    },
                )
                SettingsDivider()
                SettingsRow(
                    icon = GlassIcon.Logout,
                    title = "退出登录",
                    subtitle = "需重新输入密码",
                    iconTint = GlassColors.Danger,
                    iconBg = GlassColors.RedSoft,
                    danger = true,
                    onClick = { confirmLogout = true },
                )
            }

            ProfileSectionLabel("关于")
            SettingsGroup(Modifier.padding(horizontal = 16.dp)) {
                SettingsRow(
                    icon = GlassIcon.Refresh,
                    title = "检查更新",
                    subtitle = "当前版本 ${BuildConfig.VERSION_NAME}",
                    iconTint = GlassColors.Blue,
                    iconBg = GlassColors.BlueSoft,
                    onClick = onOpenUpdate,
                    trailing = {
                        if (!updateAvailableVersion.isNullOrBlank()) {
                            IosPill("新版本", GlassColors.BlueDeep, GlassColors.BlueSoft)
                        }
                    },
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "像素光束 · ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 16.sp),
                color = GlassColors.InkFaint,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showSwitch) {
        LaunchedEffect(showSwitch) {
            val kept = settings.knownAccounts().filter { item ->
                val status = runCatching { api.sessionStatus(item.second) }.getOrNull()
                if (status == 401) {
                    settings.forgetAccount(item.first)
                    false
                } else {
                    true
                }
            }
            switchAccounts = kept
        }
        SwitchAccountSheet(
            accounts = switchAccounts,
            current = username,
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

    if (showThemeSheet) {
        val labels = listOf("跟随系统", "浅色", "深色")
        val currentLabel = when (themeMode) {
            "light" -> "浅色"
            "dark" -> "深色"
            else -> "跟随系统"
        }
        OptionSheet(
            title = "主题",
            options = labels,
            selected = currentLabel,
            onSelect = { label ->
                val mode = when (label) {
                    "浅色" -> "light"
                    "深色" -> "dark"
                    else -> "system"
                }
                themeMode = mode
                settings.themeMode = mode
                ThemeState.mode = mode
                showThemeSheet = false
            },
            onDismiss = { showThemeSheet = false },
        )
    }

    if (confirmLogout) {
        GlassDialog(
            title = "退出登录？",
            message = "下次需要重新输入密码登录。",
            confirmLabel = "退出登录",
            danger = true,
            onConfirm = {
                confirmLogout = false
                onLogout()
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

private fun formatBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
        b >= 1_048_576L -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
        b >= 1024L -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
}

@Composable
private fun ProfileSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp, letterSpacing = 0.4.sp),
        fontWeight = FontWeight.Bold,
        color = GlassColors.InkSoft,
        modifier = Modifier.padding(start = 19.dp, end = 19.dp, top = 18.dp, bottom = 7.dp),
    )
}

@Composable
private fun AdminStat(value: String, label: String) {
    Column {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
            color = Color.White.copy(alpha = 0.66f),
        )
    }
}

@Composable
private fun SwitchAccountSheet(
    accounts: List<Triple<String, String, String>>?,
    current: String,
    onPick: (String) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialogSurface(onDismiss = onDismiss) {
        Text(
            "切换账号",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
            fontWeight = FontWeight.Bold,
            color = GlassColors.Ink,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )
        Spacer(Modifier.height(14.dp))
        if (accounts == null) {
            Text(
                "正在检查这些账号…",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = GlassColors.InkSoft,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        } else if (accounts.isEmpty()) {
            Text(
                "没有可快速切换的已保存账号",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = GlassColors.InkSoft,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
        accounts.orEmpty().forEach { (user, _, role) ->
            val isCurrent = user.equals(current, ignoreCase = true)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .then(
                        if (isCurrent) {
                            Modifier
                                .background(GlassColors.BlueSoft, RoundedCornerShape(16.dp))
                                .border(1.dp, GlassColors.Blue.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        } else {
                            Modifier.liquidGlass(RoundedCornerShape(16.dp), GlassTone.Frost, elevation = 2.dp)
                        }
                    )
                    .clickable(
                        enabled = !isCurrent,
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                    ) { if (!isCurrent) onPick(user) }
                    .padding(11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GradientAvatar(user, size = 38.dp, corner = 12.dp, guest = role != "admin")
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            user,
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.Bold,
                            color = GlassColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IosPill(
                            if (role == "admin") "管理员" else "普通账号",
                            if (role == "admin") GlassColors.BlueDeep else GlassColors.InkSoft,
                            if (role == "admin") GlassColors.BlueSoft else GlassColors.Fill,
                        )
                        if (isCurrent) IosPill("当前", GlassColors.OkInk, GlassColors.GreenSoft)
                    }
                }
                if (!isCurrent) GlassChevron(Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        GlassButton(
            onClick = onAdd,
            filled = true,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            Text("登录其他账号", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
    }
}

/* ───────────────────────── 服务器与诊断（原设置页） ───────────────────────── */

@Composable
internal fun ConnectionScreen(
    api: WorkbenchApi,
    settings: Settings,
    initial: String,
    isAdmin: Boolean,
    permissionRevision: Int = 0,
    routeVersion: Int = 0,
    onBack: () -> Unit,
    onSave: (String, Boolean) -> Unit,
    onBindingCleared: () -> Unit,
    onRouteChanged: () -> Unit,
    onRequestResolve: () -> Unit = {},
) {
    var url by remember { mutableStateOf(initial) }
    var fallback by remember { mutableStateOf(settings.fallbackUrl) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var routeInfo by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var crashHistory by remember { mutableStateOf(CrashLog.history(context)) }
    var lanUrl by remember { mutableStateOf(settings.lanUrl) }
    var autoRoute by remember { mutableStateOf(settings.autoRoute) }
    var routeMode by remember { mutableStateOf(settings.routeMode) }
    val initialBase = remember { settings.baseUrl }
    val initialFallback = remember { settings.fallbackUrl }
    val initialLan = remember { settings.lanUrl }

    fun normalizeUrl(raw: String): String = UrlPolicy.normalize(raw)

    fun routeText(): String {
        val latency = Endpoints.activeLatencyMs
        val suffix = if (latency >= 0) " · ${latency}ms" else ""
        return "当前：${Endpoints.activeLabel(settings)} · ${Endpoints.displayBase(settings).removePrefix("http://").removePrefix("https://")}$suffix"
    }

    fun lanDiagText(): String = when {
        settings.lanUrl.isBlank() -> "局域网地址尚未探测到/未填写"
        Endpoints.lastLanProbeOk -> "局域网探测：${settings.lanUrl} 可用"
        LocalNetworkPermission.isRequired(context) && !LocalNetworkPermission.isGranted(context) ->
            "未授予「本地网络」权限：Android 17 会拦截 192.168.x.x 访问"
        Endpoints.lanAuthRequired -> "局域网探测：会话或口令未通过（401），请重新登录/检查"
        else -> "局域网探测：${settings.lanUrl} 不可达（检查同一 Wi-Fi / Windows 防火墙）"
    }

    LaunchedEffect(Unit, permissionRevision, routeVersion) { routeInfo = routeText() }

    fun effectiveAddresses(
        normalizedBase: String,
        normalizedFallback: String,
        normalizedLan: String,
    ): Triple<String, String, String> {
        val baseChanged = normalizedBase != normalizeUrl(initialBase)
        val staleFallback = normalizeUrl(initialFallback)
        val staleLan = normalizeUrl(initialLan)
        val fallbackValue = if (baseChanged && normalizedFallback == staleFallback) "" else normalizedFallback
        val lanValue = if (baseChanged && normalizedLan == staleLan) "" else normalizedLan
        return Triple(normalizedBase, fallbackValue, lanValue)
    }

    val handleBack: () -> Unit = handleBack@{
        if (busy) return@handleBack
        val normalized = normalizeUrl(url)
        val normalizedFallback = normalizeUrl(fallback)
        val normalizedLan = normalizeUrl(lanUrl)
        when {
            normalized.isBlank() -> {
                result = "主地址必须是有效的 https:// 地址（不支持 http://）"
            }
            fallback.isNotBlank() && normalizedFallback.isBlank() -> {
                result = "备用地址只支持 https://"
            }
            lanUrl.isNotBlank() && normalizedLan.isBlank() -> {
                result = "局域网地址只支持 https://"
            }
            else -> {
                val (baseToSave, fallbackToSave, lanToSave) =
                    effectiveAddresses(normalized, normalizedFallback, normalizedLan)
                val bindingCleared = settings.updateServerAddresses(baseToSave, fallbackToSave, lanToSave)
                settings.autoRoute = autoRoute
                url = settings.baseUrl
                fallback = settings.fallbackUrl
                lanUrl = settings.lanUrl
                onSave(settings.baseUrl, bindingCleared)
                if (bindingCleared) {
                    onBindingCleared()
                } else {
                    if (autoRoute) onRequestResolve()
                    onBack()
                }
            }
        }
    }

    BackHandler(enabled = !busy) { handleBack() }
    Column(Modifier.fillMaxSize()) {
        IosNavBar(title = "服务器与诊断", backLabel = "我的", onBack = handleBack)
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        ) {
            GlassSectionLabel("服务器地址")
            GlassCard(Modifier.fillMaxWidth()) {
                GlassTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = "主地址",
                    placeholder = Settings.DEFAULT_BASE.ifBlank { "https://服务器地址:8189" },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Spacer(Modifier.height(10.dp))
                GlassTextField(
                    value = fallback,
                    onValueChange = { fallback = it },
                    label = "备用地址",
                    placeholder = Settings.DEFAULT_FALLBACK.ifBlank { "https://xxx.ts.net" },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Spacer(Modifier.height(14.dp))
                GlassButton(
                    onClick = {
                        val normalized = normalizeUrl(url)
                        val normalizedFallback = normalizeUrl(fallback)
                        val normalizedLan = normalizeUrl(lanUrl)
                        when {
                            normalized.isBlank() -> {
                                result = "主地址必须是有效的 https:// 地址（不支持 http://）"
                                return@GlassButton
                            }
                            fallback.isNotBlank() && normalizedFallback.isBlank() -> {
                                result = "备用地址只支持 https://"
                                return@GlassButton
                            }
                            lanUrl.isNotBlank() && normalizedLan.isBlank() -> {
                                result = "局域网地址只支持 https://"
                                return@GlassButton
                            }
                        }
                        val (baseToSave, fallbackToSave, lanToSave) =
                            effectiveAddresses(normalized, normalizedFallback, normalizedLan)
                        url = baseToSave
                        fallback = fallbackToSave
                        lanUrl = lanToSave
                        busy = true
                        result = null
                        val bindingCleared = settings.updateServerAddresses(baseToSave, fallbackToSave, lanToSave)
                        settings.autoRoute = autoRoute
                        url = settings.baseUrl
                        fallback = settings.fallbackUrl
                        lanUrl = settings.lanUrl
                        onSave(settings.baseUrl, bindingCleared)
                        if (bindingCleared) {
                            busy = false
                            // 地址变化已按安全策略清掉旧服务器凭据与证书 pin：回登录页重新验证身份
                            onBindingCleared()
                            return@GlassButton
                        }
                        scope.launch {
                            Endpoints.resolve(context, settings)
                            lanUrl = settings.lanUrl
                            onRouteChanged()
                            routeInfo = routeText()
                            val t0 = System.currentTimeMillis()
                            val me = runCatching { api.me() }.getOrNull()
                            val cost = System.currentTimeMillis() - t0
                            result = if (me != null) {
                                "连接成功 · 单程 ${cost}ms · 线路 ${Endpoints.activeLabel(settings)}"
                            } else {
                                "连不上 $normalized（${cost}ms）"
                            }
                            busy = false
                        }
                    },
                    enabled = !busy,
                    filled = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (busy) "测试中…" else "保存并测试",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                result?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = if (it.startsWith("连接成功")) GlassColors.Ok else GlassColors.Warn,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "服务器轮换证书后需重新固定",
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
                            onBindingCleared()
                        },
                    )
                }
            }

            GlassSectionLabel("线路")
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("自动选路", style = MaterialTheme.typography.bodyMedium, color = GlassColors.Ink)
                        Text(
                            "同 Wi-Fi 优先局域网",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = GlassColors.InkSoft,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassSwitch(checked = autoRoute, onCheckedChange = { on ->
                        autoRoute = on
                        settings.autoRoute = on
                        if (on) {
                            if (lanUrl.isNotBlank() && normalizeUrl(lanUrl).isBlank()) {
                                result = "局域网地址只支持 https://"
                            } else {
                                scope.launch {
                                    Endpoints.resolve(context, settings)
                                    lanUrl = settings.lanUrl
                                    onRouteChanged()
                                    routeInfo = routeText()
                                }
                            }
                        }
                    })
                }
                if (autoRoute && LocalNetworkPermission.isRequired(context) && !LocalNetworkPermission.isGranted(context)) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(GlassColors.OrangeSoft, RoundedCornerShape(14.dp))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "需要「本地网络」权限",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                                fontWeight = FontWeight.Bold,
                                color = GlassColors.WarnInk,
                            )
                            Text(
                                "Android 17 需要此权限才能访问局域网。",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = GlassColors.WarnInk,
                                lineHeight = 14.sp,
                            )
                        }
                        MiniButton(
                            label = "去授权",
                            color = GlassColors.WarnInk,
                            background = GlassColors.Surface.copy(alpha = 0.65f),
                            onClick = { LocalNetworkPermission.openSettings(context) },
                        )
                    }
                }
                if (autoRoute) {
                    Spacer(Modifier.height(12.dp))
                    GlassTextField(
                        value = lanUrl,
                        onValueChange = { lanUrl = it },
                        label = "局域网地址",
                        placeholder = "https://192.168.x.x:8189",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MiniButton(
                            label = "保存并重新检测",
                            color = GlassColors.BlueDeep,
                            background = GlassColors.BlueSoft,
                            onClick = {
                                val normalizedLan = normalizeUrl(lanUrl)
                                if (lanUrl.isNotBlank() && normalizedLan.isBlank()) {
                                    result = "局域网地址只支持 https://"
                                } else {
                                    settings.autoRoute = autoRoute
                                    val cleared = settings.updateServerAddresses(
                                        settings.baseUrl,
                                        settings.fallbackUrl,
                                        normalizedLan,
                                    )
                                    lanUrl = settings.lanUrl
                                    if (cleared) {
                                        onBindingCleared()
                                    } else {
                                        scope.launch {
                                            Endpoints.resolve(context, settings)
                                            lanUrl = settings.lanUrl
                                            onRouteChanged()
                                            routeInfo = routeText()
                                        }
                                    }
                                }
                            },
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                routeInfo,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                color = GlassColors.InkSoft,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                lanDiagText(),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = if (Endpoints.lastLanProbeOk) GlassColors.Ok else GlassColors.InkFaint,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.height(10.dp))
                    Text(routeInfo, style = MaterialTheme.typography.labelSmall, color = GlassColors.InkSoft)
                    Spacer(Modifier.height(2.dp))
                    Text(lanDiagText(), style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "线路模式",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                            color = GlassColors.InkSoft,
                        )
                        Text(
                            if (routeMode == "fallback") "强制公网兜底" else "自动选路",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = if (routeMode == "fallback") GlassColors.Warn else GlassColors.Ok,
                        )
                    }
                    if (routeMode == "fallback") {
                        Spacer(Modifier.width(8.dp))
                        MiniButton(
                            label = "切回自动选路",
                            color = GlassColors.BlueDeep,
                            background = GlassColors.BlueSoft,
                            onClick = {
                                settings.routeMode = "auto"
                                routeMode = "auto"
                                scope.launch {
                                    Endpoints.resolve(context, settings)
                                    lanUrl = settings.lanUrl
                                    onRouteChanged()
                                    routeInfo = routeText()
                                }
                            },
                        )
                    }
                }
            }

            GlassSectionLabel("Tailscale")
            GlassCard(Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (Tailscale.isInstalled(context)) {
                        MiniButton(
                            label = "打开 Tailscale",
                            color = GlassColors.BlueDeep,
                            background = GlassColors.BlueSoft,
                            onClick = { Tailscale.open(context) },
                        )
                    }
                    MiniButton(
                        label = "系统 VPN 设置",
                        onClick = { Tailscale.openVpnSettings(context) },
                    )
                }
            }

            GlassSectionLabel("诊断")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                MiniButton(
                    label = "清空崩溃日志",
                    onClick = {
                        CrashLog.clear(context)
                        crashHistory = emptyList()
                    },
                )
            }
            if (crashHistory.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "崩溃记录（最近 ${crashHistory.size} 份）",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassColors.Danger,
                            modifier = Modifier.weight(1f),
                        )
                        MiniButton(
                            label = "复制最新",
                            color = GlassColors.BlueDeep,
                            background = GlassColors.BlueSoft,
                            onClick = {
                                crashHistory.firstOrNull()?.second?.let { clipboard.setText(AnnotatedString(it)) }
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    crashHistory.forEachIndexed { index, (name, log) ->
                        if (index > 0) Spacer(Modifier.height(8.dp))
                        Text(
                            "$name · " + log.lineSequence().take(3).joinToString(" / "),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = GlassColors.InkSoft,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
