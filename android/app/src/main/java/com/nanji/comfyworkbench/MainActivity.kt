package com.nanji.comfyworkbench

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.nanji.comfyworkbench.data.CrashLog
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.ui.AppRoot
import com.nanji.comfyworkbench.ui.WorkbenchTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(applicationContext)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 安卓 15+ 会强制给系统栏加对比度遮罩，表现为顶部/底部一条深色带
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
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
