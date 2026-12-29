package com.nanji.comfyworkbench.ui

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.LocalNetworkPermission
import com.nanji.comfyworkbench.data.WorkbenchApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val GALLERY_FETCH_LIMIT = 200
internal const val GALLERY_PAGE = 60
internal const val QUEUE_FETCH_LIMIT = 100
internal const val LIST_BOTTOM_PAD = 28

/** 页面/Activity 是否处于前台（RESUMED）；用于暂停后台时的轮询循环。 */
@Composable
internal fun rememberAppForeground(): androidx.compose.runtime.State<Boolean> {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val state = remember {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
    }
    androidx.compose.runtime.DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            state.value = owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return state
}

/** 当前是否有可用网络（Wi-Fi/移动/VPN 任一），用于离线提示与恢复后自动重试。 */
@Composable
internal fun rememberNetworkAvailable(): androidx.compose.runtime.State<Boolean> {
    val context = LocalContext.current
    fun current(): Boolean {
        return runCatching {
            val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val network = cm?.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }
    val state = remember { mutableStateOf(current()) }
    androidx.compose.runtime.DisposableEffect(context) {
        val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                state.value = true
            }
            override fun onLost(network: android.net.Network) {
                state.value = current()
            }
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                state.value = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
        onDispose { runCatching { cm?.unregisterNetworkCallback(callback) } }
    }
    return state
}

@Composable
internal fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = WbColors.Blue, strokeWidth = 2.5.dp)
    }
}

/** 带鉴权头的图片：/api/image 和 JSON 接口一样要会话 cookie，Coil 默认请求带不上。 */
@Composable
internal fun AuthedImage(
    api: WorkbenchApi,
    image: ImageRef,
    width: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = image.filename,
) {
    val context = LocalContext.current
    val identity = api.requestIdentity()
    val request = remember(identity, image.filename, image.subfolder, image.type, image.mtime, width) {
        val cacheKey = "img|$identity|${image.type}|${image.subfolder}|${image.filename}|${image.mtime}|$width"
        ImageRequest.Builder(context)
            .data(api.imageUrl(image, width))
            .memoryCacheKey(cacheKey)
            .diskCacheKey(cacheKey)
            .apply {
                api.authHeaders().forEach { (key, value) -> addHeader(key, value) }
                crossfade(true)
            }
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription ?: image.filename,
        contentScale = contentScale,
        placeholder = ColorPainter(WbColors.Surface3),
        error = ColorPainter(WbColors.Surface3),
        modifier = modifier,
    )
}

/**
 * 看图器用的大图：带明确的「加载中 / 失败可重试」状态；失败只重试当前请求，不切换/清空当前线路。
 */
@Composable
internal fun ViewerImage(
    api: WorkbenchApi,
    image: ImageRef,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var attempt by remember(image) { mutableStateOf(0) }
    val identity = api.requestIdentity()
    val request = remember(identity, image.filename, image.subfolder, image.type, image.mtime, attempt) {
        val cacheKey = "view|$identity|${image.type}|${image.subfolder}|${image.filename}|${image.mtime}|$attempt"
        ImageRequest.Builder(context)
            .data(api.imageUrl(image, 1280))
            .memoryCacheKey(cacheKey)
            .diskCacheKey(cacheKey)
            .apply {
                api.authHeaders().forEach { (key, value) -> addHeader(key, value) }
                crossfade(true)
            }
            .build()
    }
    SubcomposeAsyncImage(
        model = request,
        contentDescription = contentDescription ?: image.filename,
        contentScale = ContentScale.Fit,
        modifier = modifier,
        loading = {
            // 看图器始终是深色场景：骨架用深色，避免浅色主题下出现大片白底
            WbSkeleton(
                Modifier.fillMaxSize(),
                androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                baseColor = Color(0xFF1B1B20),
                highlightColor = Color(0xFF2C2C34),
            )
        },
        error = { state ->
            val reason = state.result.throwable?.message?.take(80) ?: "网络中断或解码失败"
            LaunchedEffect(state.result.throwable, attempt) {
                if (attempt == 0) {
                    delay(1200)
                    attempt = 1
                }
            }
            Box(
                Modifier.fillMaxSize().background(Color(0xFF111114)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    Modifier.padding(bottom = 18.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "高清图没加载出来：$reason",
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    WbButton(onClick = {
                        attempt += 1
                    }) {
                        Text(
                            if (attempt == 0) "重试" else "再试一次",
                            color = WbColors.Ink,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        },
    )
}

/** 局域网没走成时给一句能操作的话（没有就返回 null）。 */
internal fun lanHintNow(context: android.content.Context? = null): String? = when {
    Endpoints.lanAuthRequired -> "局域网认证失败 · 请重新登录"
    context != null && !Endpoints.lastLanProbeOk && Endpoints.lanPermissionDenied &&
        LocalNetworkPermission.isRequired(context) && !LocalNetworkPermission.isGranted(context) ->
        "局域网不可用 · 请允许本地网络权限"
    else -> null
}

/**
 * 保存图片到系统相册（MediaStore）。整段写盘在 IO 线程；失败抛带原因的中文异常。
 */
internal suspend fun saveImageToGallery(
    context: android.content.Context,
    bytes: ByteArray,
    name: String,
): android.net.Uri = withContext(Dispatchers.IO) {
        val safeName = name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_")
            .trim()
            .takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?.take(120)
            ?: "image.png"
        val mime = when {
            safeName.endsWith(".jpg", true) || safeName.endsWith(".jpeg", true) -> "image/jpeg"
            safeName.endsWith(".webp", true) -> "image/webp"
            safeName.endsWith(".gif", true) -> "image/gif"
            safeName.endsWith(".bmp", true) -> "image/bmp"
            else -> "image/png"
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ComfyWorkbench")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法写入相册：系统没有返回保存位置")
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法写入相册：存储不可用或没有写入权限")
            output.use { it.write(bytes) }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        uri
    }

// 这几个格式化只在主线程 UI 里用，复用同一份实例即可（非线程安全，别拿到 IO 线程并发用）。
private val TimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
private val ClockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
private val DayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

internal fun formatTime(ts: Double): String {
    if (ts <= 0) return "-"
    return TimeFormat.format(Date((ts * 1000).toLong()))
}

/** 「刚刚刷新」用的时分，比如 23:26。 */
internal fun formatClock(ms: Long): String =
    if (ms <= 0) "" else ClockFormat.format(Date(ms))

internal fun dayLabel(ts: Double): String {
    if (ts <= 0) return "未知日期"
    return DayFormat.format(Date((ts * 1000).toLong()))
}

internal fun favKey(image: ImageRef): String =
    "${image.type.ifBlank { "output" }}/${image.subfolder.replace("\\", "/")}/${image.filename}"
