package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Tailscale 联动。安卓不允许第三方应用直接开关别的 VPN 应用（这是系统安全限制），
 * 所以只能做到「一键跳转 + 回到前端自动重连」。
 */
object Tailscale {
    private const val PKG = "com.tailscale.ipn"

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(PKG, 0)
        true
    }.getOrDefault(false)

    /** 直接拉起 Tailscale 主界面；没装就跳应用商店。 */
    fun open(context: Context): Boolean {
        val manager = context.packageManager
        val launch = manager.getLaunchIntentForPackage(PKG)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(launch); true }.getOrDefault(false)
        }
        val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PKG"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(store); true }.getOrDefault(false)
    }
}
