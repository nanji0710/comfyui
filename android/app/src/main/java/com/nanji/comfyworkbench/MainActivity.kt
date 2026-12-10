package com.nanji.comfyworkbench

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.ui.AppRoot
import com.nanji.comfyworkbench.ui.WorkbenchTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = Settings(applicationContext)
        val api = WorkbenchApi(settings)
        setContent {
            WorkbenchTheme {
                AppRoot(api, settings)
            }
        }
    }
}
