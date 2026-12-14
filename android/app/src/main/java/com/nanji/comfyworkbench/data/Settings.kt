package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("workbench", Context.MODE_PRIVATE)

    /** 主地址：Tailscale 固定 IP（外网/移动网络用） */
    var baseUrl: String
        get() = prefs.getString("base_url", null) ?: DEFAULT_BASE
        set(value) {
            prefs.edit().putString("base_url", value.trim().trimEnd('/')).apply()
        }

    /**
     * 局域网地址（同一 Wi-Fi 下更快）。
     * 留空 = 自动探测：App 会通过主地址读一次 `/api/info` 的 `lan_ip`，存到这里。
     */
    var lanUrl: String
        get() = prefs.getString("lan_url", "").orEmpty()
        set(value) {
            prefs.edit().putString("lan_url", value.trim().trimEnd('/')).apply()
        }

    /** 自动切换线路：同一 Wi-Fi 走局域网，否则走主地址（Tailscale）。 */
    var autoRoute: Boolean
        get() = prefs.getBoolean("auto_route", true)
        set(value) {
            prefs.edit().putBoolean("auto_route", value).apply()
        }

    /** 局域网入口的访问口令（Tailscale 用不到，留空即可） */
    var accessToken: String
        get() = prefs.getString("access_token", "").orEmpty()
        set(value) {
            prefs.edit().putString("access_token", value.trim()).apply()
        }

    /** 登录后服务端下发的会话 Cookie（账户身份；所有权限都由它决定） */
    var sessionToken: String
        get() = prefs.getString("session_token", "").orEmpty()
        set(value) {
            prefs.edit().putString("session_token", value).apply()
        }

    /** 配对后服务端下发的设备 cookie（局域网身份） */
    var deviceCookie: String
        get() = prefs.getString("device_cookie", "").orEmpty()
        set(value) {
            prefs.edit().putString("device_cookie", value).apply()
        }

    /**
     * 备用线路：主地址（Tailscale）连不上时自动切过去，通常是 Tailscale Funnel 的固定公网地址。
     * 公网入口没有管理权限，只能生成/看图，用来兜底保证能继续用。
     * 留空 = 关闭兜底。
     */
    var fallbackUrl: String
        get() = prefs.getString("fallback_url", DEFAULT_FALLBACK).orEmpty()
        set(value) {
            prefs.edit().putString("fallback_url", value.trim().trimEnd('/')).apply()
        }

    /** 上次登录用的用户名/密码：下次打开 App 预填在登录页里（只存在本机） */
    var savedUsername: String
        get() = prefs.getString("saved_username", "").orEmpty()
        set(value) {
            prefs.edit().putString("saved_username", value.trim()).apply()
        }

    var savedPassword: String
        get() = prefs.getString("saved_password", "").orEmpty()
        set(value) {
            prefs.edit().putString("saved_password", value).apply()
        }

    /** 本机登录过的账号（用户名 + 会话令牌 + 角色），用来在设置页里快捷切换 */
    fun knownAccounts(): List<Triple<String, String, String>> {
        val raw = prefs.getString("known_accounts", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val user = o.optString("u")
                val token = o.optString("t")
                if (user.isBlank() || token.isBlank()) null else Triple(user, token, o.optString("r", "user"))
            }
        }.getOrDefault(emptyList())
    }

    fun rememberAccount(username: String, token: String, role: String) {
        if (username.isBlank() || token.isBlank()) return
        val list = knownAccounts().filterNot { it.first.equals(username, ignoreCase = true) } +
            Triple(username, token, role)
        val arr = JSONArray()
        list.forEach { (u, t, r) ->
            arr.put(JSONObject().put("u", u).put("t", t).put("r", r))
        }
        prefs.edit().putString("known_accounts", arr.toString()).apply()
    }

    fun forgetAccount(username: String) {
        val list = knownAccounts().filterNot { it.first.equals(username, ignoreCase = true) }
        val arr = JSONArray()
        list.forEach { (u, t, r) ->
            arr.put(JSONObject().put("u", u).put("t", t).put("r", r))
        }
        prefs.edit().putString("known_accounts", arr.toString()).apply()
    }

    fun tokenFor(username: String): String? =
        knownAccounts().firstOrNull { it.first.equals(username, ignoreCase = true) }?.second

    /** 线路选择：auto = 优先 Tailscale、慢/不通时自动切公网；fallback = 手动强制走公网兜底 */
    var routeMode: String
        get() = prefs.getString("route_mode", "auto").orEmpty()
        set(value) {
            prefs.edit().putString("route_mode", if (value == "fallback") "fallback" else "auto").apply()
        }

    companion object {
        const val DEFAULT_BASE = "http://100.x.y.z:8189"
        const val DEFAULT_FALLBACK = "https://comfyui-host.tailxxxx.ts.net"
    }
}
