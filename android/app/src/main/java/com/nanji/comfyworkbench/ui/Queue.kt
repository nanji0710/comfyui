package com.nanji.comfyworkbench.ui

import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.withoutSeeds
import com.nanji.comfyworkbench.data.RunMonitor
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

private fun sentClock(seconds: Double): String =
    if (seconds <= 0) "—"
    else SentClockFormat.format(Date((seconds * 1000).toLong()))

private fun statusLabel(status: String): String = when (status) {
    "done" -> "已完成"
    "partial" -> "部分完成"
    "running" -> "正在生成"
    "queued" -> "排队中"
    "error" -> "失败"
    "cancelled" -> "已取消"
    else -> status
}

private fun activeStatusText(run: QueueRun): String = when {
    run.displayStatus == "queued" -> "排队等待"
    run.isFinishing -> "正在收尾"
    run.isActuallyGenerating || run.status == "running" -> "正在生成"
    else -> "等待前序任务"
}

private data class StatusLook(val tint: Color, val bg: Color, val icon: WbIcon)

private fun statusLook(status: String): StatusLook = when (status) {
    "running" -> StatusLook(WbColors.Blue, WbColors.BlueSoft, WbIcon.Sparkles)
    "queued" -> StatusLook(WbColors.Warn, WbColors.OrangeSoft, WbIcon.Clock)
    "done" -> StatusLook(WbColors.BlueDeep, WbColors.BlueSoft, WbIcon.Check)
    "partial" -> StatusLook(WbColors.Warn, WbColors.OrangeSoft, WbIcon.Check)
    "error" -> StatusLook(WbColors.Danger, WbColors.RedSoft, WbIcon.Info)
    "cancelled" -> StatusLook(WbColors.InkSoft, WbColors.Fill, WbIcon.Close)
    else -> StatusLook(WbColors.InkSoft, WbColors.Fill, WbIcon.Clock)
}

private fun statusPillBg(status: String): Color = when (status) {
    "running", "queued" -> WbColors.BlueSoft
    "done" -> WbColors.BlueSoft
    "partial" -> WbColors.OrangeSoft
    "error" -> WbColors.RedSoft
    else -> WbColors.Fill
}

private fun statusPillFg(status: String): Color = when (status) {
    "running", "queued" -> WbColors.BlueDeep
    "done" -> WbColors.BlueDeep
    "partial" -> WbColors.WarnInk
    "error" -> WbColors.DangerInk
    else -> WbColors.InkSoft
}

private fun formatDuration(seconds: Double): String {
    if (seconds <= 0.0 || !seconds.isFinite()) return ""
    val s = seconds.toLong()
    return if (s >= 60) "%d:%02d".format(s / 60, s % 60) else "%02d:%02d".format(0, s)
}

/** 任务页：全部 / 进行中 / 已结束筛选，运行卡带进度条与取消，已结束卡可看作品/重新调整。 */
@Composable
fun QueueScreen(
    api: WorkbenchApi,
    onGoGenerate: () -> Unit,
    onOpenGallery: () -> Unit = {},
    onOpenTemplate: (String, String) -> Unit = { _, _ -> },
) {
    val monitorState by RunMonitor.state.collectAsState()
    val runs = monitorState?.runs ?: WorkbenchStore.queue
    var failed by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var pendingCancel by remember { mutableStateOf<QueueRun?>(null) }
    var reusingId by remember { mutableStateOf<String?>(null) }
    var againId by remember { mutableStateOf<String?>(null) }
    val updatedAt = monitorState?.updatedAt?.takeIf { it > 0 } ?: WorkbenchStore.queueAt
    var tick by remember { mutableStateOf(0) }
    var visibleCount by remember { mutableStateOf(QUEUE_PAGE) }
    var filterIndex by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val listState = WorkbenchStore.queueScroll
    val context = LocalContext.current

    DisposableEffect(Unit) {
        RunMonitor.watch("queue")
        onDispose { RunMonitor.unwatch("queue") }
    }

    LaunchedEffect(tick) {
        val force = tick > 0
        if (!force && runs != null &&
            !WorkbenchStore.isStale(WorkbenchStore.queueAt, WorkbenchStore.TTL_QUEUE)
        ) {
            return@LaunchedEffect
        }
        loading = true
        failed = null
        val refreshed = RunMonitor.refreshNow(minIntervalMs = if (force) 0L else 600L)
        if (refreshed == null) failed = "刷新失败，请检查网络"
        loading = false
    }

    val hasActive = runs?.any { it.status == "queued" || it.status == "running" } == true
    LaunchedEffect(hasActive) {
        if (hasActive) {
            GenerationIslandService.ensureStarted(context)
            RunMonitor.ensurePolling()
        }
    }

    val list = runs
    val all = list.orEmpty()
    val activeCount = all.count { it.status == "queued" || it.status == "running" }
    val doneCount = all.size - activeCount
    val filtered = remember(all, filterIndex) {
        when (filterIndex) {
            1 -> all.filter { it.status == "queued" || it.status == "running" }
            2 -> all.filter { it.status != "queued" && it.status != "running" }
            else -> all
        }
    }
    val visibleRuns = remember(filtered, visibleCount) { filtered.take(visibleCount) }

    fun reuseParams(run: QueueRun) {
        if (reusingId != null) return
        if (run.templateId.isBlank()) {
            Toast.makeText(context, "这个任务没有关联的工作流", Toast.LENGTH_SHORT).show()
            return
        }
        reusingId = run.id
        scope.launch {
            try {
                val info = api.run(run.id)
                if (info.params.isEmpty()) {
                    Toast.makeText(context, "这次任务没有保存可复用的参数", Toast.LENGTH_SHORT).show()
                } else {
                    WorkbenchStore.saveDraft(
                        templateId = run.templateId,
                        values = info.params,
                        randomSeeds = emptyMap(),
                        batch = 1,
                        pro = false,
                    )
                    Toast.makeText(context, "已带入上次参数", Toast.LENGTH_SHORT).show()
                    onOpenTemplate(run.templateId, run.templateName)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "读取任务参数失败：${e.message ?: "网络错误"}", Toast.LENGTH_LONG).show()
            } finally {
                reusingId = null
            }
        }
    }

    fun againRun(run: QueueRun) {
        if (againId != null) return
        if (run.templateId.isBlank()) {
            Toast.makeText(context, "这个任务没有关联的工作流", Toast.LENGTH_SHORT).show()
            return
        }
        againId = run.id
        scope.launch {
            try {
                val info = api.run(run.id)
                if (info.params.isEmpty()) {
                    Toast.makeText(context, "这次任务没有保存可复用的参数", Toast.LENGTH_SHORT).show()
                } else {
                    val startedAt = System.currentTimeMillis()
                    val newRunId = api.generate(run.templateId, info.params.withoutSeeds(), 1, varySeed = true)
                    WorkbenchStore.saveActiveRun(newRunId, run.templateId, startedAt, "")
                    GenerationIslandService.startForRun(context, newRunId, run.templateName, startedAt, 1)
                    runCatching { RunMonitor.refreshNow() }
                    Toast.makeText(context, "已提交 1 张", Toast.LENGTH_SHORT).show()
                    tick += 1
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "提交失败：${e.message ?: "网络错误"}", Toast.LENGTH_LONG).show()
            } finally {
                againId = null
            }
        }
    }

    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        if (list == null) {
            QueueSkeleton()
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "queue-head") {
                    LargeHead(
                        title = "任务",
                        subtitle = buildString {
                            append(if (loading) "刷新中…" else "自动刷新")
                            if (updatedAt > 0) append(" · ${formatClock(updatedAt)} 更新")
                        },
                        actions = {
                            CircleRefreshButton(loading = loading, onClick = { tick += 1 })
                        },
                    )
                }
                item(key = "queue-filter") {
                    Box(Modifier.padding(top = 3.dp, bottom = 2.dp)) {
                        WbSegmented(
                            options = listOf("全部 ${all.size}", "进行中 $activeCount", "已结束 $doneCount"),
                            selectedIndex = filterIndex,
                            onSelect = { filterIndex = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                failed?.let { message ->
                    item(key = "queue-error") {
                        WbCard(Modifier.fillMaxWidth(), onClick = { tick += 1 }) {
                            Text(message, style = MaterialTheme.typography.bodySmall, color = WbColors.Danger)
                            Text("点一下重试", style = MaterialTheme.typography.labelSmall, color = WbColors.InkFaint)
                        }
                    }
                }
                if (all.isEmpty()) {
                    item(key = "queue-empty") {
                        EmptyState(
                            icon = WbIcon.List,
                            title = if (failed != null) "任务读取失败" else "当前没有任务",
                            message = failed.orEmpty(),
                            actionLabel = if (failed != null) null else "去生成一张",
                            onAction = { if (failed == null) onGoGenerate() else tick += 1 },
                        )
                    }
                } else if (filtered.isEmpty()) {
                    item(key = "queue-filter-empty") {
                        EmptyState(
                            icon = WbIcon.List,
                            title = if (filterIndex == 1) "没有进行中的任务" else "没有已结束的任务",
                        )
                    }
                } else {
                    items(visibleRuns, key = { it.id }) { run ->
                        TaskCard(
                            run = run,
                            onCancel = { pendingCancel = run },
                            onOpenGallery = onOpenGallery,
                            onOpenTemplate = onOpenTemplate,
                            onReuseParams = { reuseParams(run) },
                            reuseBusy = reusingId == run.id,
                            onAgain = { againRun(run) },
                            againBusy = againId == run.id,
                        )
                    }
                    if (visibleRuns.size < filtered.size) {
                        item(key = "queue-more") {
                            WbButton(
                                onClick = { visibleCount += QUEUE_PAGE },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "加载更多（还有 ${filtered.size - visibleRuns.size} 条）",
                                    color = WbColors.InkSoft,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    pendingCancel?.let { run ->
        WbDialog(
            title = "取消生成？",
            message = "「${run.templateName.ifBlank { "未命名工作流" }}」正在生成，取消后本次进度将丢失，需要重新提交。",
            confirmLabel = "取消生成",
            danger = true,
            onConfirm = {
                pendingCancel = null
                scope.launch {
                    runCatching { api.cancel(run.id) }
                        .onSuccess { cancelled ->
                            Toast.makeText(
                                context,
                                if (cancelled) "已取消" else "任务已经结束",
                                Toast.LENGTH_SHORT,
                            ).show()
                            tick += 1
                        }
                        .onFailure {
                            val code = (it as? com.nanji.comfyworkbench.data.ApiException)?.code
                            Toast.makeText(
                                context,
                                if (code == 404) "任务已经结束" else "取消失败：${it.message}",
                                Toast.LENGTH_LONG,
                            ).show()
                            tick += 1
                        }
                }
            },
            onDismiss = { pendingCancel = null },
        )
    }
}

@Composable
private fun TaskCard(
    run: QueueRun,
    onCancel: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenTemplate: (String, String) -> Unit,
    onReuseParams: () -> Unit,
    reuseBusy: Boolean,
    onAgain: () -> Unit,
    againBusy: Boolean,
) {
    val displayStatus = run.displayStatus
    val look = statusLook(displayStatus)
    val active = run.isActive
    val progressKnown = active && run.progress in 0..100
    var liveSeconds by remember(run.id) { mutableStateOf(0.0) }
    LaunchedEffect(run.id, active) {
        if (!active) return@LaunchedEffect
        while (true) {
            liveSeconds = ((System.currentTimeMillis() / 1000.0) - run.createdAt).coerceAtLeast(0.0)
            delay(1000)
        }
    }
    val source = run.addr.takeIf { it.isNotBlank() } ?: "本机管理"
    val totalCount = run.totalCount
    val subtitle = when {
        run.status == "error" && !run.error.isNullOrBlank() -> run.error.orEmpty()
        run.status == "partial" -> listOfNotNull(
            run.error?.trim()?.takeIf { it.isNotBlank() } ?: "部分图片生成失败",
            "$totalCount 张",
            source,
        ).joinToString(" · ")
        active -> "剩余 ${run.remainingCount} 张 / 共 $totalCount 张 · ${activeStatusText(run)} · $source"
        else -> "$totalCount 张 · $source"
    }
    val meta = "${sentClock(run.createdAt)} 提交"
    val durationText = if (active) formatDuration(liveSeconds) else formatDuration(run.duration ?: 0.0)

    WbCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .size(42.dp)
                    .background(look.bg, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(look.icon, Modifier.size(21.dp), tint = look.tint)
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        run.templateName.ifBlank { "未命名工作流" },
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    IosPill(statusLabel(displayStatus), statusPillFg(displayStatus), statusPillBg(displayStatus))
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = if (run.status == "error") WbColors.Danger else WbColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (durationText.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    durationText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkFaint,
                )
            }
        }
        if (active) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TaskProgressBar(if (progressKnown) run.progress else null)
                }
                if (progressKnown) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${run.progress}%",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = WbColors.BlueDeep,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                meta,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                color = WbColors.InkSoft,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    active -> {
                        MiniButton(
                            label = "查看进度",
                            color = WbColors.BlueDeep,
                            background = WbColors.BlueSoft,
                            onClick = { onOpenTemplate(run.templateId, run.templateName) },
                        )
                        MiniButton(
                            label = "取消",
                            color = WbColors.DangerInk,
                            background = WbColors.RedSoft,
                            onClick = onCancel,
                        )
                    }
                    run.status == "done" || run.status == "partial" -> {
                        MiniButton(
                            label = "看作品",
                            color = WbColors.BlueDeep,
                            background = WbColors.BlueSoft,
                            onClick = onOpenGallery,
                        )
                        MiniButton(
                            label = if (reuseBusy) "读取中…" else "复用参数",
                            color = WbColors.Ink,
                            background = WbColors.Fill,
                            enabled = !reuseBusy && run.templateId.isNotBlank(),
                            onClick = onReuseParams,
                        )
                        MiniButton(
                            label = when {
                                againBusy -> "提交中…"
                                run.status == "partial" -> "重试"
                                else -> "再来一张"
                            },
                            color = WbColors.BlueDeep,
                            background = WbColors.BlueSoft,
                            enabled = !againBusy && run.templateId.isNotBlank(),
                            onClick = onAgain,
                        )
                    }
                    else -> {
                        if (run.templateId.isNotBlank() && run.status == "error") {
                            MiniButton(
                                label = if (reuseBusy) "读取中…" else "复用参数",
                                color = WbColors.Ink,
                                background = WbColors.Fill,
                                enabled = !reuseBusy,
                                onClick = onReuseParams,
                            )
                        }
                        MiniButton(
                            label = if (run.status == "error") "调整后重试" else "重新生成",
                            color = WbColors.BlueDeep,
                            background = WbColors.BlueSoft,
                            onClick = { onOpenTemplate(run.templateId, run.templateName) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskProgressBar(progress: Int? = null) {
    if (progress != null) {
        val fraction by animateFloatAsState(
            targetValue = progress.coerceIn(0, 100) / 100f,
            label = "task-progress-value",
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(WbColors.Track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(listOf(WbColors.Blue, Color(0xFF8B6CFF)))),
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "task-progress")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "task-progress-slide",
    )
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(50))
            .background(WbColors.Track),
    ) {
        val track = maxWidth
        Box(
            Modifier
                .width(track * 0.38f)
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(Brush.horizontalGradient(listOf(WbColors.Blue, Color(0xFF67B7FF))))
                .graphicsLayer {
                    translationX = track.toPx() * (-0.38f + progress * 1.38f)
                },
        )
    }
}

@Composable
private fun QueueSkeleton() {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                WbSkeleton(Modifier.width(100.dp).height(30.dp), RoundedCornerShape(10.dp))
                WbSkeleton(Modifier.width(170.dp).height(13.dp), RoundedCornerShape(6.dp))
            }
            WbSkeleton(Modifier.size(40.dp), RoundedCornerShape(50))
        }
        WbSkeleton(Modifier.fillMaxWidth().height(40.dp), RoundedCornerShape(12.dp))
        repeat(4) { WbSkeletonCard(height = 118.dp) }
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
