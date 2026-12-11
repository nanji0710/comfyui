package com.nanji.comfyworkbench

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.nanji.comfyworkbench.data.CrashLog
import com.nanji.comfyworkbench.data.Notifications
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.ui.AppRoot
import com.nanji.comfyworkbench.ui.WorkbenchTheme

class MainActivity : ComponentActivity() {

    /** Android 13+ 通知权限：只申请一次，拒绝后 Notifications 里会自动静默跳过。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(applicationContext)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 安卓 15+ 会强制给系统栏加对比度遮罩，表现为顶部/底部一条深色带
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
        Notifications.ensureChannel(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val settings = Settings(applicationContext)
        // 先把上次的模板/图库/队列从磁盘装回内存：冷启动第一帧就有内容，再后台刷新
        WorkbenchStore.load(applicationContext, settings.baseUrl)
        val api = WorkbenchApi(settings)
        setContent {
            WorkbenchTheme {
                AppRoot(api, settings)
            }
        }
    }
}
