package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.SharedPreferences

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

    /** 配对后服务端下发的设备 cookie（局域网身份） */
    var deviceCookie: String
        get() = prefs.getString("device_cookie", "").orEmpty()
        set(value) {
            prefs.edit().putString("device_cookie", value).apply()
        }

    companion object {
        const val DEFAULT_BASE = "http://100.x.y.z:8189"
    }
}
