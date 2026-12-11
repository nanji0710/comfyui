package com.nanji.comfyworkbench.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.util.Locale

/**
 * Tailscale 联动（可复用的小工具，不做任何 UI）。
 *
 * ## 为什么只能「拉起」，不能「自动连上」
 * 安卓的 VPN 安全模型不允许第三方 App 打开/关闭**别的** App 的 VPN：
 * 只有持有系统签名授权的 `BIND_VPN_SERVICE` 的 `VpnService` 才能建立隧道，
 * 而 `VpnService.prepare()` 也只能弹出「本应用」的授权界面，不能替 Tailscale 做决定。
 * 所以本 App 能做的极限只有三件事：
 *  1. 把 Tailscale 主界面拉到前台，让用户点一下 Connect（[open]）；
 *  2. 回到前台后由上层（AppRoot）轮询 `me()` 自动进入；
 *  3. 引导用户去系统「设置 → 网络和互联网 → VPN → Tailscale → 始终开启的 VPN」，
 *     由系统在开机 / 切换网络时自动拉起 Tailscale 并恢复隧道 ——
 *     这是安卓上唯一能做到「开机自动连」的官方途径，第三方 App 无权替用户打开它。
 *
 * ## 前提
 * `AndroidManifest.xml` 必须声明 `<queries><package android:name="com.tailscale.ipn" /></queries>`。
 * 否则 Android 11+ 的软件包可见性限制会让 [isInstalled] / [open] 永远失败
 * （0.8.1 就是因为漏了这段，`isInstalled()` 恒为 false，自动拉起逻辑一次都没跑过）。
 *
 * ## 约定
 * 本文件所有对外函数都不会抛异常：失败一律返回 `false` / `false` / `false`，
 * 调用方（AppRoot）可以安全地在启动、重试、协程里直接调用。
 */
object Tailscale {

    private const val TAG = "Tailscale"

    /** Tailscale 官方安装包名（Google Play 版与 GitHub 版一致）。 */
    private const val PKG = "com.tailscale.ipn"

    /**
     * 各版本 / 各渠道 Tailscale 的启动 Activity 候选。
     * `getLaunchIntentForPackage()` 拿不到时逐个用显式 ComponentName 兜底。
     */
    private val MAIN_ACTIVITIES = listOf(
        "com.tailscale.ipn.ui.view.MainActivity", // 1.40+ 官方版实际路径
        "com.tailscale.ipn.MainActivity",
        "com.tailscale.ipn.ui.MainActivity",
    )

    /**
     * 手机上是否装了 Tailscale。
     *
     * 先试 `getLaunchIntentForPackage()`（顺便验证 Activity 可见），再退到 `getPackageInfo()`。
     * Android 13+ 必须使用 `PackageInfoFlags.of(0)` 的新重载；两个调用都包在 `runCatching` 里，
     * 因为包不可见时 Android 11+ 抛的是 `NameNotFoundException` 而不是返回 null。
     * 任一成功即视为已安装。
     */
    @Suppress("DEPRECATION")
    fun isInstalled(context: Context): Boolean {
        val manager = context.packageManager
        val launch = runCatching { manager.getLaunchIntentForPackage(PKG) }.getOrNull()
        if (launch != null) return true
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.getPackageInfo(PKG, PackageManager.PackageInfoFlags.of(0))
            } else {
                manager.getPackageInfo(PKG, 0)
            }
            true
        }.getOrDefault(false)
    }

    /**
     * 当前系统里是否存在一条 VPN 网络（Tailscale 连上后，`ConnectivityManager` 里就有 TRANSPORT_VPN 的网络）。
     *
     * 先看 `activeNetwork` 的能力，再遍历 `allNetworks` 兜底（部分机型开了「始终开启的 VPN」
     * 且隧道正在重连时，activeNetwork 还没切到 VPN）。两处取或。
     *
     * 注意：系统不向第三方暴露「这条 VPN 是谁的」，所以只能判断「有 VPN 在跑」，
     * 无法 100% 确认就是 Tailscale；配合 [isTailscaleAddress] 一起用更准。
     * 需要 `ACCESS_NETWORK_STATE`（manifest 已声明）。
     *
     * `ConnectivityManager.allNetworks` 在 API 36 被标记 deprecated，但目前仍是用同步方式
     * 枚举 VPN 网络的唯一公开 API（NetworkCallback 只能异步等，且要自己维护生命周期），
     * 这里保留它并抑制警告。
     */
    @Suppress("DEPRECATION")
    fun isVpnActive(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = manager.activeNetwork
        if (active != null) {
            val activeIsVpn = runCatching {
                manager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }.getOrDefault(false)
            if (activeIsVpn) return true
        }
        return runCatching {
            manager.allNetworks.any { network ->
                manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    /**
     * 用户填的地址（如 `http://100.x.y.z:8189`）是否指向 Tailscale 地址空间：
     *  - IPv4 CGNAT `100.64.0.0/10`：首段 100、第二段 64~127（如 100.x.y.z）；
     *  - IPv6 ULA `fd7a:115c:a1e0::/48`：Tailscale 的固定前缀；
     *  - MagicDNS `*.ts.net`。
     *
     * 纯字符串判断、不联网、不抛异常；解析不出 host 时返回 false。
     * 用来区分「家里 Tailscale 固定 IP」和「局域网 192.168.x.x」，从而决定要不要去拉起 Tailscale。
     */
    fun isTailscaleAddress(url: String): Boolean {
        val rawHost = extractHost(url) ?: return false
        val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase(Locale.US)
        if (host.isEmpty()) return false
        // MagicDNS：myhost.tailabcd.ts.net
        if (host.endsWith(".ts.net")) return true
        // IPv6 ULA fd7a:115c:a1e0::/48（前 3 组）
        if (host.startsWith("fd7a:115c:a1e0:")) return true
        // IPv4 100.64.0.0/10
        val parts = host.split('.')
        if (parts.size == 4) {
            val first = parts[0].toIntOrNull()
            val second = parts[1].toIntOrNull()
            if (first == 100 && second != null && second in 64..127) return true
        }
        return false
    }

    /**
     * 拉起 Tailscale 主界面。返回 `true` 表示**确实把 Tailscale 拉起来了**；
     * 若没装或拉不起来，会依次退到「应用商店 → 系统 VPN 设置」（此时返回 `false`，但界面已经跳过去了）。
     *
     * 失败链路（每一步都 `runCatching`，绝不抛异常）：
     *  1. `getLaunchIntentForPackage()` 的正常 Launcher Intent；
     *  2. 显式 [ComponentName]（三个候选 Activity）；
     *  3. `market://details?id=com.tailscale.ipn`；
     *  4. [openVpnSettings]。
     *
     * 注意：安卓不允许第三方 App 直接开启 Tailscale 的 VPN，用户仍需在 Tailscale 里点 Connect；
     * 本 App 会在回到前台后自动重试 `me()`。
     */
    fun open(context: Context): Boolean {
        // 1) 标准入口：Launcher Intent（依赖 manifest 的 <queries> 声明，否则恒为 null）
        val launch = runCatching { context.packageManager.getLaunchIntentForPackage(PKG) }.getOrNull()
        if (start(context, launch)) {
            Log.i(TAG, "已通过 launcher intent 拉起 Tailscale")
            return true
        }

        // 2) 兜底：显式 ComponentName（版本升级后 Activity 路径可能变化，或 launcher intent 被裁掉）
        for (activity in MAIN_ACTIVITIES) {
            val explicit = Intent(Intent.ACTION_MAIN).apply {
                component = ComponentName(PKG, activity)
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            if (start(context, explicit)) {
                Log.i(TAG, "已通过显式 ComponentName 拉起 Tailscale：$activity")
                return true
            }
        }

        // 3) 没装 / 被禁用：跳应用商店
        if (start(context, Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PKG")))) {
            Log.w(TAG, "拉起 Tailscale 失败，已跳应用商店")
            return false
        }

        // 4) 连商店都没有（国内 ROM 常见）：跳系统 VPN 设置，至少让用户看到「始终开启的 VPN」入口
        openVpnSettings(context)
        Log.w(TAG, "拉起 Tailscale 失败，已跳系统 VPN 设置")
        return false
    }

    /**
     * 打开系统「VPN」设置页，引导用户给 Tailscale 打开「始终开启的 VPN」（Always-on VPN）。
     *
     * 这是安卓上唯一能做到「开机 / 换网自动连」的开关，属于系统设置，第三方 App 无权代改，
     * 只能把用户送过去。按 `ACTION_VPN_SETTINGS → ACTION_WIRELESS_SETTINGS → ACTION_SETTINGS`
     * 逐级降级，兼容裁剪过的 ROM。
     */
    fun openVpnSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_VPN_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            if (start(context, intent)) return true
        }
        return false
    }

    /**
     * 给 UI 用的一句中文提示（可选 API，不调用也不影响其它功能）。
     * 说明当前卡在哪一步、以及「始终开启的 VPN」在哪里打开。
     */
    fun vpnHint(context: Context): String = when {
        !isInstalled(context) ->
            "手机还没装 Tailscale：先安装并登录同一账号再回来连接，或改用局域网地址直连。"
        isVpnActive(context) ->
            "已检测到 VPN 连接。想要开机自动连：系统设置 → 网络和互联网 → VPN → Tailscale → 打开「始终开启的 VPN」。"
        else ->
            "Tailscale 已安装但当前没有 VPN 连接：点「打开 Tailscale」并点 Connect；想要开机自动连，到系统 VPN 设置里给 Tailscale 打开「始终开启的 VPN」。"
    }

    /* ───────────────────────── 内部实现 ───────────────────────── */

    /**
     * 从用户填的地址里抠出 host，兼容：
     *  - 带 scheme：`http://100.x.y.z:8189`
     *  - 不带 scheme：`100.x.y.z:8189`（`java.net.URI` 会把 `100.x.y.z` 当非法 scheme 而解析失败）
     *  - IPv6 字面量：`http://[fd7a:115c:a1e0::1]:8189`
     *  - 带路径 / 查询串 / userinfo
     */
    private fun extractHost(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return null
        val viaUri = runCatching { java.net.URI(raw).host }.getOrNull()
        if (!viaUri.isNullOrBlank()) return viaUri

        var rest = raw
        val scheme = rest.indexOf("://")
        if (scheme >= 0) rest = rest.substring(scheme + 3)
        rest = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val at = rest.lastIndexOf('@')
        if (at >= 0) rest = rest.substring(at + 1)
        if (rest.startsWith("[")) {
            val end = rest.indexOf(']')
            if (end > 0) return rest.substring(1, end)
        }
        // 只有一个冒号才按 :port 去端口；多冒号说明是没加方括号的 IPv6，原样交给前缀判断
        val colon = rest.lastIndexOf(':')
        if (colon > 0 && rest.indexOf(':') == colon) rest = rest.substring(0, colon)
        return rest.ifBlank { null }
    }

    /**
     * 安全地 `startActivity`：统一补 `FLAG_ACTIVITY_NEW_TASK`（非 Activity Context 必需，
     * Activity Context 下也不会多开任务），并吞掉 `ActivityNotFoundException` /
     * `SecurityException` / 厂商 ROM 的奇怪异常。返回是否真的启动了。
     */
    private fun start(context: Context, intent: Intent?): Boolean {
        if (intent == null) return false
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrElse { error ->
            val target = intent.component?.flattenToShortString() ?: intent.action ?: "?"
            Log.d(TAG, "startActivity 失败（$target）：${error.javaClass.simpleName}")
            false
        }
    }
}
