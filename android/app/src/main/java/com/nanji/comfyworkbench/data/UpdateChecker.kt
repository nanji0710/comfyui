package com.nanji.comfyworkbench.data

import com.nanji.comfyworkbench.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException

/** 从发布仓库 version.json 读取到的更新信息。 */
data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val updateDate: String,
    val updateLog: String,
    val apkDownloadUrl: String,
)

/** GitHub Release 里的一条历史版本日志。 */
data class GitHubReleaseLog(
    val version: String,
    val date: String,
    val body: String,
)

/** 校验下载地址：只允许 HTTPS 且必须是本项目 GitHub Release 的下载地址。 */
internal fun isValidDownloadUrl(url: String): Boolean {
    return try {
        val u = URI(url.trim())
        u.scheme.equals("https", ignoreCase = true) &&
            u.host.equals("github.com", ignoreCase = true) &&
            u.path.orEmpty().startsWith("/nanji0710/comfyui/releases/download/")
    } catch (_: Exception) {
        false
    }
}

/** 校验版本号格式：`v?数字(.数字){1,3}`，防止远端字符串拼进文件名时带出路径片段。 */
internal fun isValidVersionName(v: String): Boolean =
    Regex("""^v?\d+(\.\d+){1,3}$""").matches(v.trim())

/** App 更新检查：只请求固定 GitHub 仓库的 version.json，并校验元数据。 */
object UpdateChecker {
    private const val VERSION_URL =
        "https://raw.githubusercontent.com/nanji0710/comfyui/main/version.json"

    suspend fun check(currentVersionCode: Int): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            // 时间戳绕过 raw.githubusercontent.com 的 CDN 缓存
            val url = URL("$VERSION_URL?t=${System.currentTimeMillis()}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "ComfyWorkbench/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("更新服务器返回 $code")
            }
            val json = conn.inputStream.bufferedReader(Charsets.UTF_8).use { readLimited(it, 256 * 1024) }
            val obj = JSONObject(json)
            val remoteCode = obj.optInt("versionCode", -1)
            if (remoteCode <= 0) throw IllegalStateException("Invalid update metadata")
            if (remoteCode <= currentVersionCode) {
                Result.success(null)
            } else {
                val versionName = obj.optString("versionName", "").trim()
                val apkUrl = obj.optString("apkDownloadUrl", "").trim()
                if (!isValidVersionName(versionName) || !isValidDownloadUrl(apkUrl)) {
                    Result.failure(IllegalStateException("Invalid update metadata"))
                } else {
                    Result.success(
                        UpdateInfo(
                            versionName = versionName,
                            versionCode = remoteCode,
                            updateDate = obj.optString("updateDate", "").trim(),
                            updateLog = obj.optString("updateLog", "").trim(),
                            apkDownloadUrl = apkUrl,
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun readLimited(reader: java.io.Reader, limit: Int): String {
        val sb = StringBuilder()
        val buf = CharArray(4096)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            sb.append(buf, 0, n)
            if (sb.length > limit) throw IllegalStateException("更新信息过大")
        }
        return sb.toString()
    }
}

/** 读取 GitHub Releases 列表，作为「历史版本日志」数据源。 */
object GitHubReleaseLogs {
    private const val API_URL =
        "https://api.github.com/repos/nanji0710/comfyui/releases?per_page=30"

    suspend fun fetch(): Result<List<GitHubReleaseLog>> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ComfyWorkbench/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val error = conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(160).orEmpty()
                return@withContext Result.failure(IllegalStateException("GitHub API $code：$error"))
            }
            val json = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val array = JSONArray(json)
            val releases = buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    if (item.optBoolean("draft", false)) continue
                    val tag = item.optString("tag_name").trim().trimStart('v', 'V')
                    if (tag.isBlank()) continue
                    add(
                        GitHubReleaseLog(
                            version = tag,
                            date = item.optString("published_at", "").take(10),
                            body = item.optString("body", "").trim(),
                        )
                    )
                }
            }
            Result.success(releases)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}

internal fun updateCheckErrorMessage(error: Throwable): String = when (error) {
    is UnknownHostException, is SocketTimeoutException -> "网络连接超时，请检查网络后重试"
    is IOException -> "无法连接到更新服务器，请检查网络后重试"
    else -> when {
        error.message?.contains("Invalid update metadata") == true ->
            "更新信息校验失败（版本号或下载地址不合法），已拒绝本次更新"
        error is org.json.JSONException -> "更新信息解析失败，远端数据格式可能有问题"
        else -> "检查失败：${error.message ?: "未知错误"}"
    }
}

internal fun updateDownloadErrorMessage(error: Throwable): String = when (error) {
    is IllegalArgumentException -> "下载地址不在允许的范围内，已停止下载"
    is UnknownHostException, is SocketTimeoutException -> "下载超时，请检查网络后重试"
    is IOException -> "下载中断，请检查网络后重试"
    else -> "下载失败：${error.message ?: "未知错误"}"
}
