package com.nanji.comfyworkbench

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.nanji.comfyworkbench.data.CrashLog
import com.nanji.comfyworkbench.data.LocalNetworkPermission
import com.nanji.comfyworkbench.data.NotificationNav
import com.nanji.comfyworkbench.data.Notifications
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.ui.AppRoot
import com.nanji.comfyworkbench.ui.ThemeState
import com.nanji.comfyworkbench.ui.WorkbenchTheme

class MainActivity : ComponentActivity() {

    private var lastLocalNetGranted = false

    /** Android 13+ 通知权限：只申请一次，拒绝后 Notifications 里会自动静默跳过。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            requestLocalNetworkIfNeeded()
        }

    /** Android 17 本地网络权限：没有它系统会拦截 192.168.x.x 局域网请求。 */
    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            lastLocalNetGranted = LocalNetworkPermission.isGranted(this)
            LocalNetworkPermission.notifyChanged()
        }

    private fun requestLocalNetworkIfNeeded() {
        if (LocalNetworkPermission.isRequired(this) && !LocalNetworkPermission.isGranted(this)) {
            localNetworkPermission.launch(LocalNetworkPermission.PERMISSION)
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        if (isFinishing || isDestroyed) return
        val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!notificationsGranted) {
            // 登录页不抢焦点弹通知权限；已登录用户才在启动时请求一次，其余可在「我的」里手动开启。
            if (Settings(applicationContext).hasStoredSession()) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        requestLocalNetworkIfNeeded()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(applicationContext)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 安卓 15+ 会强制给系统栏加对比度遮罩，表现为顶部/底部一条深色带
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
        Notifications.ensureChannel(applicationContext)
        lastLocalNetGranted = LocalNetworkPermission.isGranted(this)
        val settings = Settings(applicationContext)
        ThemeState.mode = settings.themeMode
        // 先把上次的模板/图库/队列从磁盘装回内存：冷启动第一帧就有内容，再后台刷新
        WorkbenchStore.load(applicationContext, settings.cacheKey())
        RunMonitor.init(applicationContext, settings)
        consumeRunIntent(intent)
        val api = WorkbenchApi(settings)
        setContent {
            WorkbenchTheme {
                AppRoot(api, settings)
            }
        }
        // 首帧/窗口焦点稳定后再请求运行时权限，避免权限弹窗抢焦点影响登录页输入法。
        window.decorView.post { requestRuntimePermissionsIfNeeded() }
    }

    override fun onStart() {
        super.onStart()
        RunMonitor.setAppForeground(true)
    }

    override fun onStop() {
        RunMonitor.setAppForeground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeRunIntent(intent)
    }

    /** 取出通知/灵动岛带来的 run_id 并清掉 extra，避免 Activity 重建时重复跳转。 */
    private fun consumeRunIntent(intent: Intent?) {
        val runId = intent?.getStringExtra("run_id") ?: return
        intent.removeExtra("run_id")
        NotificationNav.openRun(runId)
    }

    override fun onResume() {
        super.onResume()
        val granted = LocalNetworkPermission.isGranted(this)
        if (granted != lastLocalNetGranted) {
            lastLocalNetGranted = granted
            LocalNetworkPermission.notifyChanged()
        }
    }
}
