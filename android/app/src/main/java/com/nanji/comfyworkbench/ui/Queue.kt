package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 队列本地每页 30 条；数据一次取满后端上限（100），「加载更多」不再请求服务器。 */
private const val QUEUE_PAGE = 30

/** SimpleDateFormat 不是线程安全的：这里只做主线程 UI 格式化，复用一份实例。 */
private val SentClockFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

/** 请求发出的具体时刻（HH:mm:ss）。 */
private fun sentClock(seconds: Double): String =
    if (seconds <= 0) "—"
    else SentClockFormat.format(Date((seconds * 1000).toLong()))

private fun statusLabel(status: String): String = when (status) {
    "done" -> "已完成"
    "running" -> "生成中"
    "queued" -> "排队中"
    "error" -> "出错"
    "cancelled" -> "已取消"
    else -> status
}

/** 状态色统一从 GlassColors 取，别再各写一套十六进制。 */
private fun statusColor(status: String): Color = when (status) {
    "done" -> GlassColors.Ok
    "running" -> GlassColors.Info
    "queued" -> GlassColors.Warn
    "error" -> GlassColors.Danger
    else -> GlassColors.InkFaint
}

private fun clockSuffix(ms: Long): String = if (ms <= 0) "" else " · ${formatClock(ms)} 刷新"

/** 队列：最近 30 条生成任务，有任务在跑时每 2 秒自动刷新。 */
@Composable
fun QueueScreen(api: WorkbenchApi, onGoGenerate: () -> Unit) {
    // 缓存优先：切页签回来立刻有列表
    var runs by remember { mutableStateOf(WorkbenchStore.queue) }
    var failed by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf(WorkbenchStore.queueAt) }
    var tick by remember { mutableStateOf(0) }
    var visibleCount by remember { mutableStateOf(QUEUE_PAGE) }
    val scope = rememberCoroutineScope()
    val listState = WorkbenchStore.queueScroll

    LaunchedEffect(tick) {
        val force = tick > 0
        if (!force && runs != null &&
            !WorkbenchStore.isStale(WorkbenchStore.queueAt, WorkbenchStore.TTL_QUEUE)
        ) {
            updatedAt = WorkbenchStore.queueAt
            return@LaunchedEffect
        }
        loading = true
        failed = null
        try {
            runCatching { api.runs(QUEUE_FETCH_LIMIT) }
                .onSuccess {
                    WorkbenchStore.saveQueue(it)
                    runs = it
                    updatedAt = WorkbenchStore.queueAt
                }
                .onFailure {
                    failed = it.message
                    if (runs == null) runs = emptyList()
                }
        } finally {
            loading = false
        }
    }

    val hasActive = runs?.any { it.status == "queued" || it.status == "running" } == true
    LaunchedEffect(hasActive) {
        while (hasActive) {
            delay(2000)
            runCatching { api.runs(QUEUE_FETCH_LIMIT) }.onSuccess {
                WorkbenchStore.saveQueue(it)
                runs = it
                updatedAt = WorkbenchStore.queueAt
            }
        }
    }

    when {
        runs == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = GlassColors.MintDeep)
        }

        else -> {
            val list = runs.orEmpty()
            val visibleRuns = remember(list, visibleCount) { list.take(visibleCount) }
            if (list.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("队列空着", color = GlassColors.InkSoft, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            failed ?: "生成过的任务会出现在这里",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (failed != null) GlassColors.Danger else GlassColors.InkFaint,
                        )
                        Spacer(Modifier.height(14.dp))
                        GlassButton(onClick = onGoGenerate, filled = true) {
                            GlassIconView(GlassIcon.Sparkles, Modifier.size(16.dp), tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text("去生成一张", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when {
                                    loading -> "刷新中…"
                                    hasActive -> "有任务在跑…" + clockSuffix(updatedAt)
                                    visibleRuns.size < list.size ->
                                        "最近 ${list.size} 条（已显示 ${visibleRuns.size}）" + clockSuffix(updatedAt)
                                    else -> "最近 ${list.size} 条" + clockSuffix(updatedAt)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = GlassColors.InkSoft,
                                modifier = Modifier.weight(1f),
                            )
                            RefreshChip(loading = loading, onClick = { tick += 1 })
                        }
                    }
                    items(visibleRuns, key = { it.id }) { run ->
                        GlassCard(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(statusColor(run.status)),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            run.templateName.ifBlank { "未命名工作流" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = GlassColors.Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            statusLabel(run.status),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = statusColor(run.status),
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    // 谁、从哪、什么时候发的：时刻 · IP · 令牌
                                    Text(
                                        buildString {
                                            append(sentClock(run.createdAt))
                                            append(" · IP ")
                                            append(run.addr.ifBlank { "未记录" })
                                            append(" · 令牌 ")
                                            append(run.token.ifBlank { "未记录" })
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = GlassColors.InkSoft,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        buildString {
                                            append(timeAgo(run.createdAt))
                                            if (run.imageCount > 0) append(" · ${run.imageCount} 张")
                                            run.duration?.let { append(" · ${it}s") }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GlassColors.InkFaint,
                                    )
                                }
                            }
                            run.error?.takeIf { it != statusLabel(run.status) }?.let {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassColors.Danger,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (run.status == "queued" || run.status == "running") {
                                Spacer(Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "还在排队/生成，可以取消",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GlassColors.InkFaint,
                                        modifier = Modifier.weight(1f),
                                    )
                                    GlassChip(label = "取消", selected = false, onClick = {
                                        scope.launch {
                                            runCatching { api.cancel(run.id) }
                                            tick += 1
                                        }
                                    })
                                }
                            }
                        }
                    }
                    // 本地分页：数据一次取满 100 条，这里只增加可见数量
                    if (visibleRuns.size < list.size) {
                        item {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassChip(
                                    label = "加载更多（还有 ${list.size - visibleRuns.size} 条）",
                                    selected = false,
                                    onClick = { visibleCount += QUEUE_PAGE },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 「刚刚 / 3 分钟前 / 昨天 / 5 天前」。 */
fun timeAgo(seconds: Double): String {
    if (seconds <= 0) return "—"
    val now = System.currentTimeMillis() / 1000.0
    val diff = (now - seconds).coerceAtLeast(0.0)
    return when {
        diff < 60 -> "刚刚"
        diff < 3600 -> "${(diff / 60).toInt()} 分钟前"
        diff < 86400 -> "${(diff / 3600).toInt()} 小时前"
        diff < 172800 -> "昨天"
        else -> "${(diff / 86400).toInt()} 天前"
    }
}
