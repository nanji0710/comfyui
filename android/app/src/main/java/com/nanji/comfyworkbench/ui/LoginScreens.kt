package com.nanji.comfyworkbench.ui
import com.nanji.comfyworkbench.R
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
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


@Composable
internal fun LoginScreen(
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
    var urlError by remember { mutableStateOf<String?>(null) }
    var usernameError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var lanError by remember { mutableStateOf<String?>(null) }
    var fallbackError by remember { mutableStateOf<String?>(null) }
    var confirmResetTrust by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tailscaleInstalled = remember { Tailscale.isInstalled(context) }
    val loginForeground = rememberAppForeground()

    LaunchedEffect(Unit) {
        while (true) {
            if (loginForeground.value) {
                vpnOn = Tailscale.isVpnActive(context)
                kotlinx.coroutines.delay(2000)
            } else {
                kotlinx.coroutines.delay(5000)
            }
        }
    }

    fun normalizeUrl(raw: String): String = UrlPolicy.normalize(raw)

    fun submit() {
        if (busy) return
        val normalizedBase = normalizeUrl(url)
        val normalizedFallback = normalizeUrl(fallback)
        val normalizedLan = normalizeUrl(lanUrl)
        urlError = if (normalizedBase.isBlank()) "主地址必须是有效的 https:// 地址" else null
        usernameError = if (username.isBlank()) "请输入用户名" else null
        passwordError = if (password.isBlank()) "请输入密码" else null
        fallbackError = if (fallback.isNotBlank() && normalizedFallback.isBlank()) "备用地址只支持 https://" else null
        lanError = if (lanUrl.isNotBlank() && normalizedLan.isBlank()) "局域网地址只支持 https://" else null
        if (urlError != null || usernameError != null || passwordError != null || fallbackError != null || lanError != null) {
            status = null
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
                status = loginErrorText(e)
            } finally {
                busy = false
            }
        }
    }

    if (mustChangePassword) {
        ChangePasswordScreen(
            api = api,
            title = "设置新密码",
            description = "首次登录需要为账号设置新密码（至少 8 位），保存后进入工作台。",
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
                    listOf(WbColors.PageTop, WbColors.Bg),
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
            Spacer(Modifier.height(30.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(26.dp)),
            ) {
                Image(
                    painter = painterResource(R.drawable.v3_login_hero),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.5f to Color(0x4008090C),
                                1f to Color(0xD908090C),
                            )
                        ),
                )
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "像素光束",
                            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            "PIXEL BEAM · WORKBENCH",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, letterSpacing = 1.2.sp),
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        WbIconView(WbIcon.Sparkles, Modifier.size(19.dp), tint = Color.White)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "连接你的\n创作工作站",
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 30.sp,
                    lineHeight = 32.sp,
                    letterSpacing = (-1.2).sp,
                ),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "DARKROOM · PIXEL BEAM WORKBENCH",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, letterSpacing = 1.2.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.Blue,
                modifier = Modifier.padding(bottom = 16.dp),
            )

            // 登录卡片：账号 / 密码 / 高级地址
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(WbColors.Surface)
                    .border(1.dp, WbColors.Line, RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                LoginField(
                    label = "服务器地址",
                    icon = WbIcon.Globe,
                    value = url,
                    onValueChange = { url = it; urlError = null; status = null },
                    placeholder = Settings.DEFAULT_BASE.ifBlank { "https://服务器地址:8189" },
                    keyboardType = KeyboardType.Uri,
                    error = urlError,
                )
                LoginDivider()
                LoginField(
                    label = "用户名",
                    icon = WbIcon.User,
                    value = username,
                    onValueChange = { username = it; usernameError = null; status = null },
                    placeholder = "用户名",
                    keyboardType = KeyboardType.Text,
                    error = usernameError,
                )
                LoginDivider()
                LoginField(
                    label = "密码",
                    icon = WbIcon.Lock,
                    value = password,
                    onValueChange = { password = it; passwordError = null; status = null },
                    placeholder = "密码",
                    keyboardType = KeyboardType.Password,
                    error = passwordError,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailing = {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    showPassword = !showPassword
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            WbIconView(
                                if (showPassword) WbIcon.EyeOff else WbIcon.Eye,
                                Modifier.size(18.dp),
                                tint = WbColors.InkFaint,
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
                    WbIconView(
                        if (showAdvanced) WbIcon.ChevronDown else WbIcon.ChevronRight,
                        Modifier.size(15.dp),
                        tint = WbColors.Blue,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        "局域网与备用地址",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = WbColors.Blue,
                    )
                }
                if (showAdvanced) {
                    LoginDivider()
                    LoginField(
                        label = "局域网地址（可留空）",
                        icon = WbIcon.Wifi,
                        value = lanUrl,
                        onValueChange = { lanUrl = it; lanError = null },
                        placeholder = "自动探测，如 https://192.168.x.x:8189",
                        keyboardType = KeyboardType.Uri,
                        error = lanError,
                    )
                    LoginDivider()
                    LoginField(
                        label = "备用公网地址",
                        icon = WbIcon.Link,
                        value = fallback,
                        onValueChange = { fallback = it; fallbackError = null },
                        placeholder = Settings.DEFAULT_FALLBACK.ifBlank { "https://xxx.ts.net" },
                        keyboardType = KeyboardType.Uri,
                        error = fallbackError,
                    )
                    LoginDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "服务器更换证书私钥/身份后，需要重置证书信任再登录",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkFaint,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        MiniButton(
                            label = "重置证书信任",
                            color = WbColors.InkSoft,
                            background = WbColors.Surface3,
                            onClick = { confirmResetTrust = true },
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                WbButton(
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
                        WbIconView(WbIcon.ChevronRight, Modifier.size(17.dp), tint = Color.White)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (tailscaleInstalled) {
                Spacer(Modifier.height(13.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(WbColors.Surface.copy(alpha = 0.78f), RoundedCornerShape(15.dp))
                        .border(1.dp, WbColors.Line.copy(alpha = 0.55f), RoundedCornerShape(15.dp))
                        .padding(start = 13.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WbIconView(
                        WbIcon.Wifi,
                        Modifier.size(18.dp),
                        tint = if (vpnOn) WbColors.BlueDeep else WbColors.InkSoft,
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        if (vpnOn) "Tailscale 已连接" else "Tailscale 未连接",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = if (vpnOn) WbColors.BlueDeep else WbColors.InkSoft,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (vpnOn) WbColors.Surface3 else WbColors.BlueSoft)
                            .clickable(enabled = !vpnOn, interactionSource = null, indication = null, role = Role.Button) {
                                if (!vpnOn) Tailscale.open(context)
                            }
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (vpnOn) "已连接" else "打开",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = if (vpnOn) WbColors.InkSoft else WbColors.BlueDeep,
                        )
                    }
                }
            }

            status?.let { message ->
                Spacer(Modifier.height(12.dp))
                val certIssue = message.contains("证书") || message.contains("身份")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(WbColors.RedSoft)
                        .border(1.dp, WbColors.Danger.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    WbIconView(WbIcon.Info, Modifier.size(17.dp), tint = WbColors.DangerInk)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (certIssue) "服务器证书身份不匹配" else "无法连接服务器",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.Ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                            color = WbColors.InkSoft,
                        )
                    }
                    Text(
                        "重试",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.DangerInk,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                if (!busy) submit()
                            }
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
        }
    }

    if (confirmResetTrust) {
        WbDialog(
            title = "重置证书信任？",
            message = "会清除已固定的服务器证书身份；下次登录将重新确认服务器身份。",
            confirmLabel = "重置证书信任",
            danger = true,
            onConfirm = {
                confirmResetTrust = false
                settings.resetCertPins()
                Endpoints.resetVerification()
                status = "证书信任已重置，请重新登录"
            },
            onDismiss = { confirmResetTrust = false },
        )
    }
}

/** 首次强制改密界面：两次输入至少 8 位，调用当前会话的 /api/me/password。 */
@Composable
internal fun ChangePasswordScreen(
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
        if (password.length < 8) {
            status = "新密码至少 8 位"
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
            .background(Brush.linearGradient(listOf(WbColors.PageTop, WbColors.Bg))),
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
                    .background(Brush.linearGradient(listOf(Color(0xFF65BEFF), WbColors.Blue, Color(0xFF5559EA)))),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.Lock, Modifier.size(30.dp), tint = Color.White)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                title,
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 27.sp, lineHeight = 31.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                description,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = WbColors.InkSoft,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(20.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(WbColors.Surface)
                    .border(1.dp, WbColors.Line, RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                LoginField(
                    label = "新密码（至少 8 位）",
                    icon = WbIcon.Lock,
                    value = password,
                    onValueChange = { password = it },
                    placeholder = "新密码",
                    keyboardType = KeyboardType.Password,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailing = {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    showPassword = !showPassword
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            WbIconView(
                                if (showPassword) WbIcon.EyeOff else WbIcon.Eye,
                                Modifier.size(18.dp),
                                tint = WbColors.InkFaint,
                            )
                        }
                    },
                )
                LoginDivider()
                LoginField(
                    label = "确认新密码",
                    icon = WbIcon.Lock,
                    value = confirm,
                    onValueChange = { confirm = it },
                    placeholder = "再输入一次",
                    keyboardType = KeyboardType.Password,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                )
                Spacer(Modifier.height(14.dp))
                WbButton(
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
                    color = WbColors.Warn,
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
    Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
}

@Composable
private fun LoginField(
    label: String,
    icon: WbIcon,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    error: String? = null,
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
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = when {
                error != null -> WbColors.Danger
                focused -> WbColors.BlueDeep
                else -> WbColors.InkSoft
            },
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WbIconView(icon, Modifier.size(18.dp), tint = WbColors.InkFaint)
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 26.dp)
                    .containVerticalScroll()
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
                        color = WbColors.Placeholder,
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
                        color = WbColors.Ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    cursorBrush = SolidColor(WbColors.Blue),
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
        if (error != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                error,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.Danger,
                modifier = Modifier.padding(start = 26.dp),
            )
        }
    }
}

/** 把登录失败分成账号、证书、网络三类，给出可执行的下一步。 */
private fun loginErrorText(error: Exception): String {
    if (error is ApiException) {
        return when (error.code) {
            401 -> "用户名或密码错误"
            403 -> error.message?.takeIf { it.isNotBlank() } ?: "账号被禁用或没有权限"
            400 -> error.message?.takeIf { it.isNotBlank() } ?: "登录信息不完整"
            else -> error.message?.takeIf { it.isNotBlank() } ?: "登录失败"
        }
    }
    val raw = error.message.orEmpty()
    val lower = raw.lowercase()
    return when {
        lower.contains("certificate") || lower.contains("cert") || lower.contains("ssl") ||
            lower.contains("tls") || lower.contains("pin") || raw.contains("证书") ||
            raw.contains("身份校验") || lower.contains("server_id") ->
            "服务器证书校验失败：请确认服务器地址，或展开高级地址重置证书信任后重试"
        error is java.net.UnknownHostException || error is java.net.ConnectException ||
            error is java.net.SocketTimeoutException || lower.contains("timeout") ||
            lower.contains("failed to connect") || lower.contains("unable to resolve host") ||
            lower.contains("network") || lower.contains("connect") ->
            "无法连接服务器：请检查网络、地址和端口是否可访问"
        else -> raw.takeIf { it.isNotBlank() } ?: "登录失败"
    }
}
