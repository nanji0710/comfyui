package com.nanji.comfyworkbench.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * 线路选择（全部强制 HTTPS）。
 *
 * 安全不变量：
 * 1. 只有凭据无关的 `/workbench/api/health` 验证 `server_id` 与已固定值一致后，候选线路才会被标成
 *    verified；探测、发现 LAN、配对都不会提前把会话/设备 Cookie 发给候选地址；
 * 2. 任何携带 wb_session / wb_device 的请求（含 GET 重试、fallback、上传下载、图片）只能发往
 *    verified 线路；没有验证线路时直接拒绝，不退回未验证的 baseUrl/fallbackUrl；
 * 3. `settings.serverId` 为空时绝不采用 fallback/LAN 探测返回的 server_id，必须先在主地址上
 *    通过健康检查固定身份（登录流程完成）；
 * 4. 所有认证/探测连接都走 TlsTrust（系统 CA + 私网自签 TOFU 指纹与有效期/SAN 校验）。
 */
object Endpoints {

    /** Tailscale 可能走 DERP 中转（单程 300~1200ms），探测要给足 TCP+TLS 握手时间 */
    private const val PROBE_TIMEOUT_MS = 8000
    /** 局域网直连应当很快，超时短一点，避免家里网络异常时拖慢整体选路 */
    private const val LAN_TIMEOUT_MS = 2500
    /** 公网兜底要过 Tailscale ingress，给更长的探测时间 */
    private const val FALLBACK_TIMEOUT_MS = 8000

    @Volatile
    var activeLatencyMs: Long = -1
        private set

    @Volatile
    var lastResolvedAt: Long = 0
        private set

    @Volatile
    var lastLanProbeOk: Boolean = false
        private set

    /** 局域网设备还没被电脑批准（App 已经自动建了待批准记录，等管理员点「允许」）。 */
    @Volatile
    var lanPairPending: Boolean = false
        private set

    /** 局域网探测返回 401：多半是 App 里存的访问口令和电脑上的不一致。 */
    @Volatile
    var lanAuthRequired: Boolean = false
        private set

    /** 当前走的是备用公网线路（只影响速度/地址，不影响账号权限）。 */
    @Volatile
    var activeIsFallback: Boolean = false
        private set

    /** Android 16+ 未授予「本地网络」权限时为 true；此时局域网探测会被系统拦截。 */
    @Volatile
    var lanPermissionDenied: Boolean = false
        private set

    private val mutex = Mutex()
    private val routesLock = Any()

    /**
     * 当前选中的显式线路（空串表示主地址）；真正返回给调用方前还会经过 verified 校验。
     */
    @Volatile
    private var activeUrl: String = ""

    /** 已验证线路所属的固定 server_id 与各自验证时间（毫秒）。 */
    @Volatile
    private var verifiedForId: String = ""
    @Volatile
    private var verifiedRoutes: Map<String, Long> = emptyMap()

    /** 线路选好之前，页面里的第一次请求先等一下（最多 1.5s），避免先打到慢线路上。 */
    private val ready = kotlinx.coroutines.CompletableDeferred<Unit>()

    suspend fun awaitReady() {
        kotlinx.coroutines.withTimeoutOrNull(1500) { ready.await() }
    }

    private fun norm(base: String): String = UrlPolicy.normalize(base).trimEnd('/')

    private fun markVerified(base: String, pinned: String, settings: Settings) {
        val target = norm(base)
        val verifiedId = pinned.trim()
        // TOCTOU：健康检查期间 serverId 可能被切换；只允许给发起校验时的固定 id 记账。
        if (verifiedId.isBlank() || settings.serverId.trim() != verifiedId) return
        if (target.isBlank() || !UrlPolicy.isHttps(target)) return
        synchronized(routesLock) {
            if (verifiedForId != verifiedId) {
                verifiedForId = verifiedId
                verifiedRoutes = emptyMap()
            }
            verifiedRoutes = verifiedRoutes + (target to System.currentTimeMillis())
        }
    }

    private fun unmarkVerified(base: String, pinned: String) {
        val target = norm(base)
        if (target.isBlank() || pinned.isBlank()) return
        synchronized(routesLock) {
            if (verifiedForId == pinned) verifiedRoutes = verifiedRoutes - target
        }
    }

    /** 清空本进程缓存的已验证线路/当前线路（换地址、重置证书信任或重新登录前调用）。 */
    fun resetVerification() {
        synchronized(routesLock) {
            verifiedForId = ""
            verifiedRoutes = emptyMap()
        }
        activeUrl = ""
        activeIsFallback = false
        activeLatencyMs = -1
    }

    /** 目标 base 是否已经在「当前固定 server_id」下通过凭据无关的健康检查。 */
    fun isVerifiedTarget(base: String, settings: Settings): Boolean {
        val pinned = settings.serverId.trim()
        val target = norm(base)
        if (pinned.isBlank() || target.isBlank() || !UrlPolicy.isHttps(target)) return false
        synchronized(routesLock) {
            return verifiedForId == pinned && verifiedRoutes.containsKey(target)
        }
    }

    /**
     * 当前可用于发凭据的线路。未通过 server_id 校验时返回空串——绝不退回 settings.baseUrl。
     */
    fun activeBase(settings: Settings): String {
        val primary = norm(settings.baseUrl)
        val selected = activeUrl.ifBlank { primary }
        return if (isVerifiedTarget(selected, settings)) selected else ""
    }

    /** 仅用于界面展示的当前地址（没有已验证线路时显示主地址）。 */
    fun displayBase(settings: Settings): String =
        activeBase(settings).ifBlank { norm(settings.baseUrl) }

    /** 登录时逐条试线路用：只有已通过 server_id 校验的地址才能设为 active。 */
    fun forceBase(base: String, settings: Settings): Boolean {
        val trimmed = norm(base)
        if (trimmed.isBlank() || !isVerifiedTarget(trimmed, settings)) return false
        activeUrl = trimmed
        activeIsFallback = trimmed == norm(settings.fallbackUrl)
        activeLatencyMs = -1
        lastResolvedAt = System.currentTimeMillis()
        return true
    }

    /**
     * 立刻切到公网兜底线路（主线路超时/太慢时用）。
     * 切换前先做无凭据 /api/health 校验，确认其 server_id 等于已固定值，否则绝不激活。
     */
    suspend fun useFallback(settings: Settings): Boolean = withContext(Dispatchers.IO) {
        val fallback = norm(settings.fallbackUrl)
        if (fallback.isBlank() || !UrlPolicy.isHttps(fallback)) return@withContext false
        if (!isVerifiedTarget(fallback, settings) &&
            !verifyRoute(fallback, settings, FALLBACK_TIMEOUT_MS)
        ) {
            return@withContext false
        }
        if (activeUrl == fallback) return@withContext true
        activeUrl = fallback
        activeIsFallback = true
        activeLatencyMs = -1
        lastResolvedAt = System.currentTimeMillis()
        true
    }

    /** 切回自动选路（下次 resolve 重新判断）。 */
    fun useAuto(settings: Settings) {
        activeUrl = ""
        activeIsFallback = false
        activeLatencyMs = -1
        settings.routeMode = "auto"
    }

    /** GET 失败时依次尝试的线路：只包含已通过固定 server_id 校验的主/备用地址。 */
    fun retryBases(settings: Settings): List<String> {
        val current = activeBase(settings)
        return listOf(norm(settings.baseUrl), norm(settings.fallbackUrl))
            .filter { it.isNotBlank() && UrlPolicy.isHttps(it) && it != current && isVerifiedTarget(it, settings) }
            .distinct()
    }

    fun activeLabel(settings: Settings): String {
        val base = displayBase(settings)
        val lan = norm(settings.lanUrl)
        val fallback = norm(settings.fallbackUrl)
        val primary = norm(settings.baseUrl)
        return when {
            fallback.isNotBlank() && base == fallback -> "公网兜底"
            lan.isNotBlank() && base == lan -> "局域网"
            base == primary -> if (_looksPrivate(base)) "局域网" else "Tailscale"
            _looksPrivate(base) -> "局域网"
            else -> "自定义"
        }
    }

    /** 192.168 / 10. / 172.16-31 或 .local：都当成局域网地址 */
    fun isPrivateBase(base: String): Boolean = _looksPrivate(base)

    private fun _looksPrivate(base: String): Boolean {
        val host = UrlPolicy.hostOf(base)
        if (host.endsWith(".local")) return true
        val raw = host.split('.')
        if (raw.size != 4) return false
        val parts = raw.map { part ->
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return false
            val value = part.toInt()
            if (value !in 0..255) return false
            value
        }
        return parts[0] == 10 ||
            (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            parts[0] == 127
    }

    /** 请求失败时调用：放弃当前线路，回到主地址（若主地址已验证）。 */
    fun fallback(): Boolean {
        val had = activeUrl.isNotBlank()
        activeUrl = ""
        activeIsFallback = false
        activeLatencyMs = -1
        return had
    }

    private fun hasLanInterface(): Boolean = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
        java.util.Collections.list(interfaces).any { iface ->
            if (!iface.isUp || iface.isLoopback) return@any false
            val name = iface.name.orEmpty().lowercase(Locale.ROOT)
            val looksLan = name.contains("wlan") || name.contains("wifi") || name.startsWith("eth")
            if (!looksLan) return@any false
            java.util.Collections.list(iface.inetAddresses).any { addr ->
                addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress
            }
        }
    }.getOrDefault(false)

    /**
     * 手机当前是否处在局域网（Wi‑Fi / 以太网）。
     */
    fun isOnWifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun NetworkCapabilities?.isLan(): Boolean =
            this != null && (
                hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                )
        val fromCm = cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network).isLan()
        } || cm.activeNetwork?.let { cm.getNetworkCapabilities(it).isLan() } == true
        fromCm || hasLanInterface()
    }.getOrDefault(false)

    suspend fun resolve(context: Context, settings: Settings): Boolean = withContext(Dispatchers.IO) {
        try {
            resolveLocked(context, settings)
        } finally {
            if (!ready.isCompleted) ready.complete(Unit)
        }
    }

    /**
     * 登录前建立/校验主地址身份：
     * - serverId 为空时从凭据无关的 /api/health 固定主地址 server_id；
     * - serverId 已存在时绝不覆盖，只在主地址返回不同 server_id 时返回 null。
     * 成功时主地址被标记为 verified。
     */
    suspend fun establishPrimaryIdentity(settings: Settings, timeoutMs: Int = 3000): String? =
        withContext(Dispatchers.IO) {
            val primary = norm(settings.baseUrl)
            if (!UrlPolicy.isHttps(primary)) return@withContext null
            val actual = fetchHealth(primary, settings, timeoutMs)?.serverId ?: return@withContext null
            val pinned = settings.serverId.trim()
            if (pinned.isNotBlank() && pinned != actual) {
                unmarkVerified(primary, pinned)
                return@withContext null
            }
            if (pinned.isBlank()) settings.serverId = actual
            val effectiveId = settings.serverId.trim()
            markVerified(primary, effectiveId, settings)
            effectiveId
        }

    /** 登录/选路时验证单个候选地址的 server_id，只有一致才标记为 verified。 */
    suspend fun verifyRoute(base: String, settings: Settings, timeoutMs: Int = PROBE_TIMEOUT_MS): Boolean =
        withContext(Dispatchers.IO) {
            val target = norm(base)
            val pinned = settings.serverId.trim()
            if (pinned.isBlank() || !UrlPolicy.isHttps(target)) return@withContext false
            val actual = fetchHealth(target, settings, timeoutMs)?.serverId ?: return@withContext false
            if (actual != pinned) {
                unmarkVerified(target, pinned)
                return@withContext false
            }
            markVerified(target, pinned, settings)
            true
        }

    private suspend fun resolveLocked(context: Context, settings: Settings): Boolean {
        return mutex.withLock {
            val lanPermitted = LocalNetworkPermission.isGranted(context)
            lanPermissionDenied = !lanPermitted
            val onWifi = isOnWifi(context)
            val fallback = norm(settings.fallbackUrl)
            val primaryBase = norm(settings.baseUrl)
            val hasSession = settings.sessionToken.isNotBlank()
            val autoRoute = settings.autoRoute
            val pinnedId = settings.serverId.trim()

            if (pinnedId.isBlank()) {
                // 没有固定身份时任何候选的 server_id 都不可信：清空 verified 路由，不采用、不探测走凭据。
                synchronized(routesLock) {
                    verifiedForId = ""
                    verifiedRoutes = emptyMap()
                }
                activeUrl = ""
                activeIsFallback = false
                activeLatencyMs = -1
                lastLanProbeOk = false
                lanPairPending = false
                lanAuthRequired = false
                lastResolvedAt = System.currentTimeMillis()
                return@withLock false
            }

            var lanUrl = norm(settings.lanUrl)
            if (lanUrl.isNotBlank() && !UrlPolicy.isHttps(lanUrl)) {
                settings.setDiscoveredLanUrl("")
                lanUrl = ""
            }
            if (autoRoute && onWifi && lanUrl.isBlank() && hasSession) {
                discoverLanUrl(settings)?.let {
                    settings.setDiscoveredLanUrl(it)
                    lanUrl = norm(it)
                }
            }

            suspend fun probeAll(includeFallback: Boolean): List<ProbeResult> {
                val urls = buildList {
                    if (primaryBase.isNotBlank() && UrlPolicy.isHttps(primaryBase)) add(primaryBase)
                    if (autoRoute && onWifi && lanUrl.isNotBlank() && UrlPolicy.isHttps(lanUrl)) add(lanUrl)
                    if (includeFallback && fallback.isNotBlank() && UrlPolicy.isHttps(fallback)) add(fallback)
                }.distinct()
                return coroutineScope {
                    urls.map { url ->
                        async {
                            val timeout = when (url) {
                                lanUrl -> LAN_TIMEOUT_MS
                                fallback -> FALLBACK_TIMEOUT_MS
                                else -> PROBE_TIMEOUT_MS
                            }
                            probe(url, settings, timeout)
                        }
                    }.map { it.await() }
                }
            }

            var results = probeAll(includeFallback = settings.routeMode == "fallback")
            var lanResult = if (autoRoute && onWifi && lanUrl.isNotBlank()) results.firstOrNull { it.url == lanUrl } else null

            if (autoRoute && onWifi && lanResult?.probe == null && lanUrl.isNotBlank() && hasSession) {
                val alt = discoverLanUrl(settings)?.let { norm(it) }
                if (!alt.isNullOrBlank() && alt != lanUrl) {
                    val altResult = probe(alt, settings, LAN_TIMEOUT_MS)
                    if (altResult.probe != null) {
                        settings.setDiscoveredLanUrl(alt)
                        lanUrl = alt
                        results = results.filterNot { it.url == alt } + altResult
                        lanResult = altResult
                    }
                }
            }

            // probe() 只在 /api/health 返回的 server_id == pinnedId 后才做带凭据探测；
            // 这里再过滤一次，绝不选择 server_id 缺失或不匹配的线路。
            results = results.map { result ->
                val probe = result.probe
                if (probe != null && probe.serverId != pinnedId) result.copy(probe = null) else result
            }
            lanResult = if (autoRoute && onWifi && lanUrl.isNotBlank()) results.firstOrNull { it.url == lanUrl } else null

            val primaryProbeNow = results.firstOrNull { it.url == primaryBase }?.probe
            val primaryDown = primaryProbeNow == null
            val lanUsable = autoRoute && onWifi && lanResult?.probe != null
            // 规则：家里（同一 Wi-Fi）走局域网；室外走 Tailscale；Tailscale 完全不可达时才用公网兜底。
            // 不再因为 Tailscale 较慢就切公网（DERP 中转 300~1200ms 属于正常范围）。
            val needFallback = settings.routeMode == "fallback" || primaryDown
            if (needFallback && !lanUsable && fallback.isNotBlank() && UrlPolicy.isHttps(fallback) &&
                results.none { it.url == fallback }
            ) {
                results = results + probe(fallback, settings, FALLBACK_TIMEOUT_MS)
                results = results.map { result ->
                    val probe = result.probe
                    if (probe != null && probe.serverId != pinnedId) result.copy(probe = null) else result
                }
            }

            if (autoRoute && onWifi && lanResult != null && lanResult.probe == null &&
                lanResult.code == 403 && lanResult.url.isNotBlank()
            ) {
                pairLan(lanResult.url, settings)
                lanPairPending = true
                lanAuthRequired = false
            } else if (autoRoute && onWifi && lanResult?.probe != null) {
                lanPairPending = false
                lanAuthRequired = false
            } else if (autoRoute && onWifi && lanResult != null && lanResult.code == 401) {
                lanAuthRequired = true
            } else {
                lanPairPending = false
                lanAuthRequired = false
            }
            lastLanProbeOk = lanUsable

            val primary = results.firstOrNull { it.url == primaryBase }
            val fb = results.firstOrNull { it.url == fallback && fallback.isNotBlank() }
            val chosen: ProbeResult? = when {
                !autoRoute && settings.routeMode != "fallback" -> primary?.takeIf { it.probe != null }
                settings.routeMode == "fallback" && fb?.probe != null -> fb
                autoRoute && onWifi && lanResult?.probe != null -> lanResult
                primary?.probe != null -> primary
                fb?.probe != null -> fb
                else -> null
            }
            // 本轮没探测或 server_id 不一致的旧线路全部从 verified 集合移除：
            // 服务器被替换后，上一次 resolve 留下的“已验证”记忆不能再被 base()/retry/fallback 使用。
            val verifiedNow = results.filter { it.identityOk }.associate { it.url to System.currentTimeMillis() }
            synchronized(routesLock) {
                if (verifiedForId == pinnedId) verifiedRoutes = verifiedNow
            }
            val previous = activeUrl
            val next = chosen?.url.orEmpty()
            activeUrl = next
            activeIsFallback = next.isNotBlank() && fallback.isNotBlank() && next == fallback
            activeLatencyMs = chosen?.probe?.latency ?: -1
            lastResolvedAt = System.currentTimeMillis()
            previous != next
        }
    }

    private fun discoverLanUrl(settings: Settings): String? {
        val pinnedId = settings.serverId.trim()
        if (pinnedId.isBlank()) return null
        val fallback = norm(settings.fallbackUrl)
        val candidates = listOf(
            activeBase(settings),
            norm(settings.baseUrl),
            fallback,
        ).filter { it.isNotBlank() && UrlPolicy.isHttps(it) }
            .distinct()
        for (base in candidates) {
            val timeoutMs = when (base) {
                fallback -> FALLBACK_TIMEOUT_MS
                norm(settings.lanUrl) -> LAN_TIMEOUT_MS
                else -> PROBE_TIMEOUT_MS
            }
            val info = runCatching { fetchInfo(base, settings, pinnedId, timeoutMs) }.getOrNull() ?: continue
            val reportedId = info.optString("server_id").trim()
            if (reportedId.isBlank() || reportedId != pinnedId) continue
            // 只接受 RFC1918 IPv4 字面量，拒绝 hostname/IPv6/回环/链路本地/userinfo/path 注入
            val ip = UrlPolicy.parsePrivateLanIpv4(info.optString("lan_ip")) ?: continue
            val port = info.optInt("lan_port", 0)
            if (port !in 1..65535) continue
            if (info.optString("lan_scheme", "https").lowercase() != "https") continue
            return "https://$ip:$port"
        }
        return null
    }

    /** 仅凭据无关的健康检查：读取 server_id，用于身份验证。 */
    private fun fetchHealth(base: String, settings: Settings, timeoutMs: Int = PROBE_TIMEOUT_MS): HealthInfo? {
        val target = norm(base)
        if (!UrlPolicy.isHttps(target)) return null
        val started = System.currentTimeMillis()
        val conn = runCatching {
            connect(target, "/workbench/api/health", "GET", null, settings, timeoutMs, withCredentials = false)
        }.getOrNull() ?: return null
        return try {
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.use {
                HttpLimits.readText(it, HttpLimits.TEXT_MAX_BYTES, "健康检查响应")
            }
            val obj = JSONObject(text.ifBlank { "{}" })
            val id = obj.optString("server_id").trim()
            if (id.isBlank()) null else HealthInfo(System.currentTimeMillis() - started, id)
        } catch (e: IOException) {
            null
        } catch (e: ApiException) {
            null
        } catch (e: org.json.JSONException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** 读取服务端 `/api/health` 的 server_id（不带任何凭据），用于登录前确认候选线路属于同一台服务器。 */
    suspend fun serverId(base: String, settings: Settings, timeoutMs: Int = 4000): String? =
        withContext(Dispatchers.IO) {
            val target = norm(base)
            if (!UrlPolicy.isHttps(target)) return@withContext null
            fetchHealth(target, settings, timeoutMs)?.serverId
        }

    private data class HealthInfo(val latency: Long, val serverId: String)

    private data class Probe(val latency: Long, val admin: Boolean, val serverId: String)

    private data class ProbeResult(
        val url: String,
        val probe: Probe?,
        val code: Int,
        val identityOk: Boolean = false,
    )

    /** pairing 前必须已验证身份；连接函数内部再次校验，绝不把 Cookie 发给未验证地址。 */
    private fun pairLan(base: String, settings: Settings) {
        val target = norm(base)
        if (!UrlPolicy.isHttps(target) || !isVerifiedTarget(target, settings)) return
        runCatching {
            val conn = connect(
                target, "/workbench/api/pair", "POST", "{}", settings, LAN_TIMEOUT_MS,
                withCredentials = true,
            )
            try {
                if (conn.responseCode !in 200..299) return@runCatching
                conn.headerFields.entries
                    .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                    .flatMap { it.value.orEmpty() }
                    .forEach { header ->
                        Regex("wb_device=([0-9a-fA-F]{16,64})").find(header)?.let {
                            settings.deviceCookie = it.groupValues[1]
                        }
                    }
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * 两阶段探测：先用无凭据 /api/health 比对 pinned server_id；一致才标记 verified 并带凭据
     * 调 /api/templates 检查登录/配对状态。期间绝不向未验证主机发送 Cookie。
     */
    private fun probe(base: String, settings: Settings, timeoutMs: Int = PROBE_TIMEOUT_MS): ProbeResult {
        val target = norm(base)
        if (!UrlPolicy.isHttps(target)) return ProbeResult(target, null, 1)
        val pinned = settings.serverId.trim()
        val health = fetchHealth(target, settings, timeoutMs)
            ?: return ProbeResult(target, null, 0, identityOk = false)
        if (pinned.isBlank() || health.serverId != pinned) {
            if (pinned.isNotBlank()) unmarkVerified(target, pinned)
            // 身份不匹配/未固定：probe 置空且用非 401/403 的 code，避免误触发配对或认证提示。
            return ProbeResult(target, null, -1, identityOk = false)
        }
        markVerified(target, pinned, settings)

        val started = System.currentTimeMillis()
        val conn = runCatching {
            connect(target, "/workbench/api/templates", "GET", null, settings, timeoutMs, withCredentials = true)
        }.getOrNull() ?: return ProbeResult(target, null, 0, identityOk = true)
        return try {
            val code = conn.responseCode
            if (code == 200) {
                val text = conn.inputStream.use {
                    HttpLimits.readText(it, HttpLimits.JSON_MAX_BYTES, "线路探测响应")
                }
                val obj = runCatching { JSONObject(text) }.getOrNull()
                val admin = obj?.optBoolean("admin") ?: false
                val serverId = obj?.optString("server_id").orEmpty().trim()
                if (serverId.isNotBlank() && serverId != pinned) {
                    unmarkVerified(target, pinned)
                    ProbeResult(target, null, -1, identityOk = false)
                } else {
                    ProbeResult(
                        target,
                        Probe(System.currentTimeMillis() - started, admin, health.serverId),
                        code,
                        identityOk = true,
                    )
                }
            } else {
                ProbeResult(target, null, code, identityOk = true)
            }
        } catch (e: IOException) {
            ProbeResult(target, null, 0, identityOk = true)
        } catch (e: ApiException) {
            ProbeResult(target, null, 0, identityOk = true)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 平台/配对发现需要 /api/info：先做无凭据健康检查确认 server_id，再在已验证连接上携带 Cookie。
     */
    private fun fetchInfo(
        base: String,
        settings: Settings,
        pinnedId: String,
        timeoutMs: Int = PROBE_TIMEOUT_MS,
    ): JSONObject? {
        val target = norm(base)
        if (pinnedId.isBlank() || !UrlPolicy.isHttps(target)) return null
        val health = fetchHealth(target, settings, timeoutMs) ?: return null
        if (health.serverId != pinnedId) return null
        markVerified(target, pinnedId, settings)
        val conn = connect(
            target, "/workbench/api/info", "GET", null, settings, timeoutMs, withCredentials = true
        )
        return try {
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.use {
                HttpLimits.readText(it, HttpLimits.JSON_MAX_BYTES, "服务器信息响应")
            }
            val obj = JSONObject(text.ifBlank { "{}" })
            if (obj.optString("server_id").trim() != pinnedId) null else obj
        } catch (e: IOException) {
            null
        } catch (e: ApiException) {
            null
        } catch (e: org.json.JSONException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun connect(
        base: String,
        path: String,
        method: String,
        body: String?,
        settings: Settings?,
        timeoutMs: Int = PROBE_TIMEOUT_MS,
        withCredentials: Boolean = false,
    ): HttpURLConnection {
        val target = norm(base)
        if (!UrlPolicy.isHttps(target)) throw IOException("仅允许 HTTPS 连接")
        val conn = URL("$target$path").openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection && settings != null) {
            TlsTrust.configure(conn, settings)
        }
        conn.requestMethod = method
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Accept", "application/json")
        if (withCredentials && settings != null) {
            // 双保险：调用方必须先把目标标记为 verified；这里再校验一次，否则绝不附带 Cookie。
            if (!isVerifiedTarget(target, settings)) {
                conn.disconnect()
                throw IOException("线路尚未通过服务器身份校验，拒绝发送凭据")
            }
            val cookies = buildList {
                if (settings.sessionToken.isNotBlank()) add("wb_session=${settings.sessionToken}")
                if (settings.deviceCookie.isNotBlank()) add("wb_device=${settings.deviceCookie}")
            }
            if (cookies.isNotEmpty()) conn.setRequestProperty("Cookie", cookies.joinToString("; "))
        }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        return conn
    }
}
