package com.nanji.comfyworkbench.data

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃落盘：把最近一次未捕获异常写到 filesDir/last_crash.txt。
 * 安卓 17 这种新系统上出问题，至少能拿到堆栈而不是「闪退」两个字。
 */
object CrashLog {
    private const val FILE = "last_crash.txt"
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun write(thread: Thread, throwable: Throwable) {
        val ctx = appContext ?: return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val text = buildString {
            appendLine("时间: $stamp")
            appendLine("版本: ${com.nanji.comfyworkbench.BuildConfig.VERSION_NAME} (${com.nanji.comfyworkbench.BuildConfig.VERSION_CODE})")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("机型: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("线程: ${thread.name}")
            appendLine()
            appendLine(throwable.stackTraceToString())
        }
        File(ctx.filesDir, FILE).writeText(text)
    }

    fun lastCrash(context: Context): String? =
        File(context.filesDir, FILE).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
    }
}
