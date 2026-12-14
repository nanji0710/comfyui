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
import java.net.URL

/**
 * 线路选择（0.9.3 新增）。
 *
 * 需求：同一 Wi-Fi 下自动走局域网地址（几毫秒），否则走 Tailscale 固定 IP（外网，DERP 中继 ~400ms）。
 *
 * 做法：
 *  1. 只在**有 Wi-Fi 网络**时才尝试局域网（移动网络直接跳过，省一次超时）；
 *  2. 局域网地址留空时，先通过主地址读 `/api/info` 拿到电脑的 `lan_ip` / `lan_port` 并存下来；
 *  3. 候选地址并发探测 `GET /api/templates`（比 `/api/me` 可靠：未授权会返回 403，能真正判断“能不能用”），
 *     取**最快且 200** 的那条；局域网不通/未授权就自动留在主地址；
 *  4. 选择结果放在内存里（`active`），`WorkbenchApi` 每次请求现读，所以切换即时生效；
 *  5. 请求遇到网络错误会 `fallback()` 回主地址并重试一次（只对 GET），不会把用户卡在坏线路上。
 */
object Endpoints {

    private const val PROBE_TIMEOUT_MS = 2000
    /** 公网兜底要过 Tailscale ingress，给更长的探测时间 */
    private const val FALLBACK_TIMEOUT_MS = 8000
    /** 主线路超过这个耗时就算「很慢」，如果兜底明显更快就切过去 */
    private const val SLOW_PRIMARY_MS = 2500L

    @Volatile
    var active: String? = null
        private set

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

    /** 当前走的是备用公网线路（没有管理权限）。 */
    @Volatile
    var activeIsFallback: Boolean = false
        private set

    private val mutex = Mutex()

    /** 线路选好之前，页面里的第一次请求先等一下（最多 1.5s），避免先打到慢线路上。 */
    private val ready = kotlinx.coroutines.CompletableDeferred<Unit>()

    suspend fun awaitReady() {
        kotlinx.coroutines.withTimeoutOrNull(1500) { ready.await() }
    }

    fun activeBase(settings: Settings): String = active ?: settings.baseUrl

    /** 登录时逐条试线路用：临时把 active 指到某个地址（main 用 null 表示）。 */
    fun forceBase(base: String, settings: Settings) {
        val trimmed = base.trim().trimEnd('/')
        active = if (trimmed.isBlank() || trimmed == settings.baseUrl.trimEnd('/')) null else trimmed
        activeIsFallback = trimmed.isNotBlank() && trimmed == settings.fallbackUrl.trimEnd('/')
        activeLatencyMs = -1
        lastResolvedAt = System.currentTimeMillis()
    }

    /** 立刻切到公网兜底线路（主线路超时/太慢时用）。返回是否切成功。 */
    fun useFallback(settings: Settings): Boolean {
        val fallback = settings.fallbackUrl.trim().trimEnd('/')
        if (fallback.isBlank() || active == fallback) return active == fallback
        active = fallback
        activeIsFallback = true
        activeLatencyMs = -1
        lastResolvedAt = System.currentTimeMillis()
        return true
    }

    /** 切回自动选路（下次 resolve 重新判断）。 */
    fun useAuto(settings: Settings) {
        active = null
        activeIsFallback = false
        activeLatencyMs = -1
        settings.routeMode = "auto"
    }

    /** GET 失败时依次尝试的线路：主地址 → 备用公网地址（排除当前正在用的那条）。 */
    fun retryBases(settings: Settings): List<String> {
        val current = activeBase(settings).trimEnd('/')
        return listOf(settings.baseUrl, settings.fallbackUrl)
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotBlank() && it != current }
            .distinct()
    }

    fun activeLabel(settings: Settings): String {
        val base = activeBase(settings).trim().trimEnd('/')
        val lan = settings.lanUrl.trim().trimEnd('/')
        val fallback = settings.fallbackUrl.trim().trimEnd('/')
        val primary = settings.baseUrl.trim().trimEnd('/')
        return when {
            fallback.isNotBlank() && base == fallback -> "公网兜底"
            lan.isNotBlank() && base == lan -> "局域网"
            base == primary -> if (_looksPrivate(base)) "局域网" else "Tailscale"
            _looksPrivate(base) -> "局域网"
            else -> "自定义"
        }
    }

    /** 192.168 / 10. / 172.16-31 或 .local：都当成局域网地址 */
    private fun _looksPrivate(base: String): Boolean {
        val host = base.removePrefix("http://").removePrefix("https://").substringBefore(':' ).substringBefore('/')
        if (host.endsWith(".local")) return true
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        return parts[0] == 10 ||
            (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            parts[0] == 127
    }

    /** 请求失败时调用：放弃当前线路，回到主地址。返回是否真的切换了。 */
    fun fallback(): Boolean {
        val had = active != null
        active = null
        activeLatencyMs = -1
        return had
    }

    /** 手机当前是否有 Wi-Fi 网络（Tailscale 的 VPN 网络不算）。 */
    fun isOnWifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // 只要求「存在一条 Wi-Fi 网络」：Tailscale 开着时底层 Wi-Fi 网络一样在，
        // 之前排除 VPN 标志的写法在某些机型上会把 Wi-Fi 判成 false，导致一直走 Tailscale。
        cm.allNetworks.any { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@any false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }.getOrDefault(false)

    /**
     * 重新选一次线路。返回 true 表示当前线路变了（调用方可以据此刷新页面）。
     * 注意：有缓存时界面不受影响，这里只是把后续请求切到更快的地址。
     */
    suspend fun resolve(context: Context, settings: Settings): Boolean = withContext(Dispatchers.IO) {
        try {
            resolveLocked(context, settings)
        } finally {
            if (!ready.isCompleted) ready.complete(Unit)
        }
    }

    private suspend fun resolveLocked(context: Context, settings: Settings): Boolean {
        if (!settings.autoRoute) {
            val had = active != null
            active = null
            activeIsFallback = false
            activeLatencyMs = -1
            lastResolvedAt = System.currentTimeMillis()
            return had
        }
        return mutex.withLock {
            val wifi = isOnWifi(context)
            val fallback = settings.fallbackUrl
            // 不知道局域网地址时，先通过主地址问一次服务器
            if (wifi && settings.lanUrl.isBlank()) {
                discoverLan(settings)
            }

            suspend fun probeAll(includeFallback: Boolean): List<ProbeResult> {
                val urls = buildList {
                    add(settings.baseUrl)
                    if (wifi && settings.lanUrl.isNotBlank()) add(settings.lanUrl)
                    if (includeFallback && fallback.isNotBlank()) add(fallback)
                }.distinct()
                return coroutineScope {
                    urls.map { url ->
                        async {
                            // 公网入口要过 Tailscale 的 ingress，探测时间给宽一点
                            probe(url, settings, if (url == fallback) FALLBACK_TIMEOUT_MS else PROBE_TIMEOUT_MS)
                        }
                    }.map { it.await() }
                }
            }

            // 先只探主地址 + 局域网；公网兜底要过 ingress，比较慢，
            // 只有「主线路不通 / 明显很慢 / 用户强制走公网」时才探，避免每次选路都白等。
            var results = probeAll(includeFallback = settings.routeMode == "fallback")
            var lanResult = results.firstOrNull { it.url == settings.lanUrl }
            // 存下来的局域网地址可能已经过期（换了 Wi-Fi / 路由器重新分配 IP）：
            // 清掉重新问一次，否则会一直以为「局域网不通」而永远回退 Tailscale
            if (wifi && lanResult?.probe == null && settings.lanUrl.isNotBlank()) {
                settings.lanUrl = ""
                discoverLan(settings)
                if (settings.lanUrl.isNotBlank()) {
                    results = probeAll(includeFallback = false)
                    lanResult = results.firstOrNull { it.url == settings.lanUrl }
                }
            }

            // 主线路不通、或者慢到影响使用，才去探公网兜底（探一次要过 ingress，别每次都探）
            val primaryProbeNow = results.firstOrNull { it.url == settings.baseUrl }?.probe
            val primaryDown = primaryProbeNow == null
            val primarySlow = primaryProbeNow != null && primaryProbeNow.latency > SLOW_PRIMARY_MS
            val needFallback = settings.routeMode == "fallback" || primaryDown || primarySlow
            if (needFallback && lanResult?.probe == null && fallback.isNotBlank() &&
                results.none { it.url == fallback }
            ) {
                results = results + probe(fallback, settings, FALLBACK_TIMEOUT_MS)
            }

            // 403 = 这台手机在局域网里还没被授权。主动建一条「待批准」记录：
            // 电脑上点一次「允许」，之后同一 Wi-Fi 就走局域网（否则永远回退 Tailscale）。
            if (wifi && lanResult?.probe == null && lanResult?.code == 403 && lanResult.url.isNotBlank()) {
                pairLan(lanResult.url, settings)
                lanPairPending = true
                lanAuthRequired = false
            } else if (lanResult?.probe != null) {
                lanPairPending = false
                lanAuthRequired = false
            } else if (wifi && lanResult?.code == 401) {
                // 局域网要口令，但 App 里存的不对（比如电脑上换了口令）：
                // 不静默回退，首页会提示去设置里更新口令
                lanAuthRequired = true
            } else {
                lanAuthRequired = false
            }
            lastLanProbeOk = lanResult?.probe != null

            val primary = results.firstOrNull { it.url == settings.baseUrl }
            val fb = results.firstOrNull { it.url == fallback && fallback.isNotBlank() }
            // 规则（用户定的，别再加「谁快用谁」）：
            //   同一 Wi-Fi 且局域网可达 → 永远走局域网；
            //   不在 Wi-Fi / 局域网不通 → 主地址（Tailscale），最后才是公网兜底；
            //   手动选了「公网」时按手动来。
            val chosen: ProbeResult? = when {
                settings.routeMode == "fallback" && fb?.probe != null -> fb
                wifi && lanResult?.probe != null -> lanResult
                primary?.probe != null -> {
                    val verySlow = primary.probe.latency > SLOW_PRIMARY_MS
                    if (verySlow && fb?.probe != null && fb.probe.latency * 2 < primary.probe.latency) fb else primary
                }
                fb?.probe != null -> fb
                else -> null
            }
            val previous = active
            val next = when {
                chosen == null -> null
                chosen.url == settings.baseUrl -> null
                else -> chosen.url
            }
            active = next
            activeIsFallback = next != null && fallback.isNotBlank() && next == fallback
            activeLatencyMs = chosen?.probe?.latency ?: -1
            lastResolvedAt = System.currentTimeMillis()
            previous != next
        }
    }

    /** 通过主地址读 `/api/info`，把电脑的局域网地址记下来（管理员设备才有权限，失败就算了）。 */
    private fun discoverLan(settings: Settings) {
        // 先问当前在用的线路（可能已经是局域网/兜底），主地址不通时也能拿到 lan_ip
        val current = activeBase(settings)
        val info = runCatching { fetchInfo(current, settings) }.getOrNull()
            ?: runCatching { fetchInfo(settings.baseUrl, settings) }.getOrNull()
            ?: runCatching { fetchInfo(settings.fallbackUrl, settings) }.getOrNull()
            ?: return
        val ip = info.optString("lan_ip")
        val port = info.optInt("lan_port", 0)
        if (ip.isBlank() || port <= 0) return
        // 电脑自己看到的“局域网 IP”如果是 100.x（Tailscale）或回环，就没有意义
        if (ip.startsWith("100.") || ip.startsWith("127.")) return
        settings.lanUrl = "http://$ip:$port"
    }

    private fun fetchInfo(base: String, settings: Settings): JSONObject? {
        val conn = connect("$base/workbench/api/info", "GET", null, settings)
        return try {
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(text.ifBlank { "{}" })
        } finally {
            conn.disconnect()
        }
    }

    private data class Probe(val latency: Long, val admin: Boolean)

    private data class ProbeResult(val url: String, val probe: Probe?, val code: Int)

    /**
     * 局域网还没授权时，主动调一次 `/api/pair` 建一条待批准记录（和浏览器首次打开一样），
     * 顺便把服务端下发的 `wb_device` Cookie 存下来——否则这台手机永远拿不到局域网身份。
     */
    private fun pairLan(base: String, settings: Settings) {
        runCatching {
            val conn = connect("$base/workbench/api/pair", "POST", "{}", settings)
            try {
                if (conn.responseCode !in 200..299) return@runCatching
                conn.headerFields.entries
                    .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                    .flatMap { it.value.orEmpty() }
                    .forEach { header ->
                        Regex("wb_device=([0-9a-fA-F]{16})").find(header)?.let {
                            settings.deviceCookie = it.groupValues[1]
                        }
                    }
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 探测一个地址：能拿到 200 才算可用，返回耗时 + 是否管理员（身份要和主地址一致才切）。 */
    private fun probe(base: String, settings: Settings, timeoutMs: Int = PROBE_TIMEOUT_MS): ProbeResult {
        val started = System.currentTimeMillis()
        val conn = runCatching {
            connect("$base/workbench/api/templates", "GET", null, settings, timeoutMs)
        }.getOrNull()
            ?: return ProbeResult(base, null, 0)
        return try {
            val code = conn.responseCode
            if (code == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val admin = runCatching { JSONObject(text).optBoolean("admin") }.getOrDefault(false)
                ProbeResult(base, Probe(System.currentTimeMillis() - started, admin), code)
            } else {
                ProbeResult(base, null, code)
            }
        } catch (e: IOException) {
            ProbeResult(base, null, 0)
        } finally {
            conn.disconnect()
        }
    }

    private fun connect(
        url: String,
        method: String,
        body: String?,
        settings: Settings,
        timeoutMs: Int = PROBE_TIMEOUT_MS,
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("Accept", "application/json")
        if (settings.accessToken.isNotBlank()) {
            conn.setRequestProperty("X-Workbench-Token", settings.accessToken)
        }
        val cookies = buildList {
            if (settings.sessionToken.isNotBlank()) add("wb_session=${settings.sessionToken}")
            if (settings.deviceCookie.isNotBlank()) add("wb_device=${settings.deviceCookie}")
        }
        if (cookies.isNotEmpty()) {
            conn.setRequestProperty("Cookie", cookies.joinToString("; "))
        }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        return conn
    }
}

