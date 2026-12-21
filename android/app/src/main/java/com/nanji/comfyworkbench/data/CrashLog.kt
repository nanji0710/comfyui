package com.nanji.comfyworkbench.data

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃落盘：把未捕获异常按时间保存到 filesDir/crash-logs/crash-<时间>.txt，最多保留最近 5 份。
 * 安卓 17 这种新系统上出问题，至少能拿到堆栈而不是「闪退」两个字。
 */
object CrashLog {
    private const val DIR = "crash-logs"
    private const val MAX_KEEP = 5
    private const val LEGACY_FILE = "last_crash.txt"

    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault())
    private var appContext: Context? = null
    @Volatile
    private var installed = false

    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun dir(context: Context): File = File(context.filesDir, DIR)

    private fun write(thread: Thread, throwable: Throwable) {
        val ctx = appContext ?: return
        val now = Date()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(now)
        val text = buildString {
            appendLine("时间: $stamp")
            appendLine("版本: ${com.nanji.comfyworkbench.BuildConfig.VERSION_NAME} (${com.nanji.comfyworkbench.BuildConfig.VERSION_CODE})")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("机型: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("线程: ${thread.name}")
            appendLine()
            appendLine(throwable.stackTraceToString())
        }
        val folder = dir(ctx)
        folder.mkdirs()
        // 同一秒内连续崩溃时加后缀，避免覆盖前一条
        var target = File(folder, "crash-${fileStamp.format(now)}.txt")
        var seq = 1
        while (target.exists()) {
            target = File(folder, "crash-${fileStamp.format(now)}-$seq.txt")
            seq += 1
        }
        target.writeText(text)
        prune(folder)
    }

    private fun prune(folder: File) {
        val files = folder.listFiles { file -> file.isFile && file.name.startsWith("crash-") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.drop(MAX_KEEP).forEach { runCatching { it.delete() } }
    }

    /** 最近的崩溃记录列表（新的在前）。 */
    fun history(context: Context, limit: Int = MAX_KEEP): List<Pair<String, String>> {
        val files = dir(context).listFiles { file -> file.isFile && file.name.startsWith("crash-") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        return files.take(limit).mapNotNull { file ->
            runCatching { file.name to file.readText() }.getOrNull()?.takeIf { it.second.isNotBlank() }
        }
    }

    /** 最近一次崩溃；旧版本留下的 last_crash.txt 也兼容读取。 */
    fun lastCrash(context: Context): String? =
        history(context, 1).firstOrNull()?.second
            ?: File(context.filesDir, LEGACY_FILE).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { runCatching { it.delete() } }
        File(context.filesDir, LEGACY_FILE).delete()
    }
}
