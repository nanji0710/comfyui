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

    companion object {
        const val DEFAULT_BASE = "http://100.x.y.z:8189"
    }
}
