package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat

/**
 * Android 17 的「本地网络」运行时权限（对 targetSdk 36+ 启用 Local Network
 * Protection）。没有这个权限时，访问 192.168.x.x / 局域网地址会被系统拦截
 * （EACCES / SocketException），表现就是只能走 Tailscale 或公网兜底。
 *
 * Android 16 及以下没有这个权限定义；必须按系统是否实际定义来判断，
 * 否则在这些系统上 checkSelfPermission 恒为 DENIED，反而会误伤局域网探测。
 */
object LocalNetworkPermission {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** 权限被授予/撤销或从系统设置返回时递增，用来触发重新选路。 */
    val revision = mutableStateOf(0)

    /**
     * 只有系统真的定义了这个权限才需要申请：
     * Android 16（API 36）及以下没有这个权限，Android 17 才引入；按系统实际定义判断，
     * 避免在旧系统上 checkSelfPermission 恒为 DENIED、App 自己把局域网探测关掉。
     */
    fun isRequired(context: Context): Boolean = runCatching {
        context.packageManager.getPermissionInfo(PERMISSION, 0)
        true
    }.getOrDefault(false)

    fun isGranted(context: Context): Boolean =
        !isRequired(context) ||
            ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun openSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun notifyChanged() {
        revision.value += 1
    }
}
