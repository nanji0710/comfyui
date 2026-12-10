package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.SharedPreferences

class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("workbench", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString("base_url", null) ?: DEFAULT_BASE
        set(value) {
            prefs.edit().putString("base_url", value.trim().trimEnd('/')).apply()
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
