package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import com.nanji.comfyworkbench.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

enum class InstallOutcome { Started, NeedsPermission, Failed }

/** 下载并安装 GitHub Release 里的 APK；下载过程给出进度。 */
class ApkDownloadManager(private val context: Context) {

    data class Progress(
        val downloaded: Long = 0L,
        val total: Long = 0L,
        val percentage: Int = 0,
        val speedKBps: Double = 0.0,
    ) {
        val sizeText: String
            get() = if (total > 0) "${formatBytes(downloaded)} / ${formatBytes(total)}" else formatBytes(downloaded)
        val speedText: String
            get() = String.format(Locale.US, "%.1f KB/s", speedKBps)
        val percentText: String
            get() = "$percentage%"
    }

    suspend fun download(
        url: String,
        fileName: String,
        onProgress: (Progress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        var file: File? = null
        try {
            if (!isValidDownloadUrl(url)) {
                throw IllegalArgumentException("非允许的下载地址: $url")
            }
            val safeName = File(fileName).name
            if (safeName.isBlank() || !safeName.endsWith(".apk", ignoreCase = true)) {
                throw IllegalArgumentException("下载文件名不合法")
            }
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
            dir.listFiles()
                ?.filter { it.name.startsWith("ComfyWorkbench-") && it.name.endsWith(".apk", ignoreCase = true) }
                ?.forEach { it.delete() }
            val target = File(dir, safeName)
            file = target

            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 60_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.android.package-archive")
                setRequestProperty("User-Agent", "ComfyWorkbench/${BuildConfig.VERSION_NAME}")
            }
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw Exception("服务器返回 $responseCode，请检查下载链接是否正确")
            }
            val totalSize = connection.contentLengthLong
            var downloaded = 0L
            val buffer = ByteArray(8192)
            var lastUpdateTime = System.currentTimeMillis()
            var lastUpdateBytes = 0L

            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    while (true) {
                        val bytesRead = input.read(buffer)
                        if (bytesRead < 0) break
                        output.write(buffer, 0, bytesRead)
                        downloaded += bytesRead
                        val now = System.currentTimeMillis()
                        val elapsed = now - lastUpdateTime
                        if (elapsed >= 200) {
                            val speed = if (elapsed > 0) {
                                ((downloaded - lastUpdateBytes).toDouble() / 1024) / (elapsed / 1000.0)
                            } else 0.0
                            val pct = if (totalSize > 0) {
                                ((downloaded * 100) / totalSize).toInt().coerceIn(0, 100)
                            } else 0
                            onProgress(Progress(downloaded, totalSize.coerceAtLeast(0L), pct, speed))
                            lastUpdateTime = now
                            lastUpdateBytes = downloaded
                        }
                    }
                }
            }
            runCatching { connection?.disconnect() }
            connection = null

            val total = if (totalSize > 0) totalSize else target.length()
            onProgress(Progress(target.length(), total, 100, 0.0))
            Result.success(target)
        } catch (e: Exception) {
            runCatching { file?.delete() }
            runCatching { connection?.disconnect() }
            Result.failure(e)
        }
    }

    fun install(file: File): InstallOutcome {
        if (!file.exists() || !file.isFile) return InstallOutcome.Failed
        return try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                openInstallPermissionSettings()
                InstallOutcome.NeedsPermission
            } else {
                val uri: Uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    InstallOutcome.Started
                } else {
                    InstallOutcome.Failed
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("ApkDownloadManager", "Install failed", e)
            InstallOutcome.Failed
        }
    }

    fun openInstallPermissionSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 KB"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}
