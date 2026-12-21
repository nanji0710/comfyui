package com.nanji.comfyworkbench.data

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 生成期间的前台轮询服务：把当前运行状态持续投递到系统/厂商灵动岛。
 *
 * 只显示 [GenerationIsland.NOTIFICATION_ID] 这一条岛通知，不额外发普通进度通知；
 * 任务全部结束或会话来失效时自动撤下岛并停止。支持灵动岛的设备才启动。
 */
class GenerationIslandService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile
    private var stopping = false
    @Volatile
    private var optimisticRunId: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        GenerationIsland.ensureChannel(applicationContext)
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "ComfyWorkbench:Island",
                )?.apply {
                    setReferenceCounted(false)
                    // 兜底最多持有 6 小时；正常任务结束会主动释放。
                    acquire(6 * 60 * 60 * 1000L)
                }
            }
        }
        runCatching {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "ComfyWorkbench:Island")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finishAndStop()
            return START_NOT_STICKY
        }
        // 已经在前台运行：不要用旧缓存重置当前进度，只需保持服务活着。
        if (job?.isActive == true) return START_NOT_STICKY
        stopping = false
        val submitted = submittedStateFromIntent(intent)
        val initial = submitted ?: initialFromCache() ?: GenerationIsland.State()
        try {
            val notification = GenerationIsland.buildNotification(applicationContext, initial)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    GenerationIsland.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(GenerationIsland.NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: ${t.javaClass.simpleName}")
            return START_NOT_STICKY
        }
        running = true
        acquireLocks()
        if (submitted != null) {
            // 提交生成后立刻发布乐观状态，避免返回桌面后等首轮网络轮询才出现灵动岛。
            optimisticRunId = submitted.runId
            GenerationIsland.publish(applicationContext, submitted)
        }
        if (job?.isActive != true) {
            job = scope.launch { monitor() }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        requestStop()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        requestStop()
    }

    override fun onDestroy() {
        running = false
        optimisticRunId = ""
        job?.cancel()
        scope.cancel()
        releaseLocks()
        GenerationIsland.finish(applicationContext)
        super.onDestroy()
    }

    private suspend fun monitor() {
        val ctx = applicationContext
        val settings = Settings(ctx)
        RunMonitor.init(ctx, settings)
        val startedAt = System.currentTimeMillis()
        var pendingRunId = optimisticRunId
        var lastActive: Map<String, QueueRun> =
            WorkbenchStore.queue.orEmpty().filter { it.isActive }.associateBy { it.id }
        RunMonitor.setServiceActive(true)
        RunMonitor.ensurePolling()
        try {
            while (currentCoroutineContext().isActive && !stopping) {
                if (settings.sessionToken.isBlank()) {
                    requestStop()
                    return
                }
                val snapshot = RunMonitor.state.value
                if (snapshot?.sessionExpired == true) {
                    requestStop()
                    return
                }
                if (snapshot != null) {
                    val fresh = snapshot.updatedAt >= startedAt
                    if (fresh && pendingRunId.isNotBlank()) {
                        pendingRunId = ""
                        optimisticRunId = ""
                    }
                    val runs = snapshot.runs
                    val finishedNow = mutableListOf<QueueRun>()
                    for ((id, _) in lastActive) {
                        val now = runs.firstOrNull { it.id == id } ?: continue
                        if (!now.isActive && now.status in FINISHED_STATUSES) {
                            finishedNow.add(now)
                            val elapsedMs = ((now.duration ?: 0.0) * 1000).toLong().coerceAtLeast(0)
                            Notifications.notifyRunFinished(
                                context = ctx,
                                templateName = now.templateName,
                                runId = now.id,
                                status = now.status,
                                imageCount = now.imageCount,
                                elapsedMs = elapsedMs,
                                error = now.error,
                            )
                        }
                    }
                    val active = runs.filter { it.isActive }
                    val anchor = maxOf(startedAt, snapshot.lastSuccessAt)
                    if (snapshot.reconnecting && System.currentTimeMillis() - anchor > 120_000) {
                        requestStop()
                        return
                    }
                    val keepOptimistic = !fresh && pendingRunId.isNotBlank() &&
                        System.currentTimeMillis() - startedAt < 8000 &&
                        runs.none { it.id == pendingRunId }
                    if (keepOptimistic) {
                        // 保留提交时的乐观通知，等 RunMonitor 拿到服务端确认状态后再覆盖。
                    } else if (active.isNotEmpty()) {
                        lastActive = active.associateBy { it.id }
                        GenerationIsland.publish(
                            ctx,
                            stateFor(active, reconnecting = snapshot.reconnecting),
                        )
                    } else if (snapshot.reconnecting) {
                        if (lastActive.isNotEmpty()) {
                            GenerationIsland.publish(
                                ctx,
                                stateFor(lastActive.values.toList(), reconnecting = true),
                            )
                        }
                    } else if (fresh) {
                        if (lastActive.isNotEmpty()) {
                            // 生成刚结束时先短暂显示完成态，避免收尾间隙把岛切成「排队中」。
                            finishedNow.firstOrNull()?.let { finished ->
                                GenerationIsland.publish(ctx, completionState(finished))
                            }
                            lastActive = emptyMap()
                            delay(2200)
                            val after = RunMonitor.refreshNow()
                            val activeAfter = after.orEmpty().filter { it.isActive }
                            if (activeAfter.isNotEmpty()) {
                                lastActive = activeAfter.associateBy { it.id }
                                GenerationIsland.publish(ctx, stateFor(activeAfter))
                                delay(500)
                                continue
                            }
                        }
                        requestStop()
                        return
                    } else if (lastActive.isNotEmpty()) {
                        // 服务刚启动、共享快照还来自本地缓存：先展示缓存状态，等待 RunMonitor 拉取新状态。
                        GenerationIsland.publish(ctx, stateFor(lastActive.values.toList()))
                    }
                }
                delay(1000)
            }
        } finally {
            RunMonitor.setServiceActive(false)
        }
    }

    private fun effectiveProgress(run: QueueRun): Int {
        if (run.progress in 0..100) return run.progress
        val total = run.totalCount.coerceAtLeast(1)
        val remaining = run.remainingCount.coerceIn(0, total)
        val done = (total - remaining).coerceIn(0, total)
        return done * 100 / total
    }

    private fun stateFor(
        active: List<QueueRun>,
        reconnecting: Boolean = false,
    ): GenerationIsland.State {
        val anyExecuting = active.any { it.isActuallyGenerating }
        val primary = active.firstOrNull { it.isActuallyGenerating }
            ?: active.firstOrNull { it.status == "running" }
            ?: active.first()
        val total = primary.totalCount.coerceAtLeast(1)
        val remaining = primary.remainingCount.coerceIn(0, total)
        val done = (total - remaining).coerceIn(0, total)
        val primaryReal = primary.progress.takeIf { it in 0..100 }
        val primaryFallback = done * 100 / total
        val totalRemaining = active.sumOf { it.remainingCount }
        val multi = active.size > 1
        val anyRealProgress = active.any { it.progress in 0..100 }
        val weightSum = active.sumOf { it.totalCount.coerceAtLeast(1) }.coerceAtLeast(1)
        val aggregate = active.sumOf { effectiveProgress(it) * it.totalCount.coerceAtLeast(1) } / weightSum
        val progress = if (multi) aggregate else (primaryReal ?: primaryFallback)
        val hasProgress = if (multi) anyRealProgress else primaryReal != null
        // status=running 但 executing=false 且没有其他任务在跑，通常是 ComfyUI 已出图、
        // workbench 还在收尾写 history 的 1~2 秒间隙：不能误报成「排队中」。
        val busy = primary.isActuallyGenerating || (primary.status == "running" && !anyExecuting)
        val anyBusy = busy || anyExecuting
        val elapsed = (System.currentTimeMillis() / 1000.0 - primary.createdAt).coerceAtLeast(0.0).toLong()
        val detail = (when {
            multi && anyBusy -> {
                val pct = if (hasProgress) " · 总进度 $progress%" else ""
                "${active.size} 个任务 · 剩余 $totalRemaining 张$pct"
            }
            multi -> "排队中 · ${active.size} 个任务 · 共 $totalRemaining 张"
            busy && remaining == 0 -> "生成完成，正在保存结果…"
            busy && hasProgress -> "正在生成 · 已完成 $done/$total · $progress% · 已用 ${formatElapsed(elapsed)}"
            busy && total > 1 -> "正在生成 · 已完成 $done/$total · 已用 ${formatElapsed(elapsed)}"
            busy -> "正在生成 · 已用 ${formatElapsed(elapsed)}"
            else -> "排队中 · 共 $total 张"
        }) + if (reconnecting) " · 网络较慢，重连中…" else ""
        val indeterminate = if (multi) {
            anyBusy && !hasProgress
        } else {
            busy && primaryReal == null && total <= 1 && remaining > 0
        }
        val shortText = when {
            multi && anyBusy -> if (hasProgress) "${active.size}个 $progress%" else "${active.size}个任务"
            multi -> "排队 ${active.size}个"
            busy && remaining == 0 -> "即将完成"
            busy && hasProgress -> "$progress%"
            busy && total > 1 -> "$done/$total"
            busy -> "生成中"
            else -> "排队中"
        }
        val title = primary.templateName.ifBlank { "像素光束" }
        return GenerationIsland.State(
            runId = primary.id,
            title = if (multi) "$title +${active.size - 1}" else title,
            detail = detail,
            shortText = shortText,
            progress = progress,
            indeterminate = indeterminate,
            activeCount = active.size,
            remaining = remaining,
            total = total,
            elapsedSec = elapsed,
            executing = busy,
        )
    }

    private fun completionState(run: QueueRun): GenerationIsland.State {
        val elapsed = ((run.duration ?: 0.0).coerceAtLeast(0.0)).toLong()
        val done = run.status == "done"
        val partial = run.status == "partial"
        val cancelled = run.status == "cancelled"
        val shortText = when {
            done -> "已完成"
            partial -> "部分完成"
            cancelled -> "已取消"
            else -> "生成失败"
        }
        val detail = when {
            done -> "生成完成 · 共 ${run.imageCount.coerceAtLeast(1)} 张 · 耗时 ${formatElapsed(elapsed)}"
            partial -> "部分完成 · 已出 ${run.imageCount.coerceAtLeast(0)} 张" +
                (run.error?.trim()?.take(40)?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") +
                " · 耗时 ${formatElapsed(elapsed)}"
            cancelled -> "已取消 · 耗时 ${formatElapsed(elapsed)}"
            else -> run.error?.trim()?.take(60).orEmpty().ifBlank { "生成失败" }
        }
        return GenerationIsland.State(
            runId = run.id,
            title = run.templateName.ifBlank { "像素光束" },
            detail = detail,
            shortText = shortText,
            progress = if (done || partial) 100 else 0,
            indeterminate = false,
            activeCount = 0,
            remaining = 0,
            total = run.totalCount,
            elapsedSec = elapsed,
            executing = false,
        )
    }

    private fun submittedStateFromIntent(intent: Intent?): GenerationIsland.State? {
        val runId = intent?.getStringExtra(EXTRA_RUN_ID).orEmpty().trim()
        if (runId.isBlank()) return null
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().trim().ifBlank { "像素光束" }
        val createdAt = intent?.getLongExtra(EXTRA_STARTED_AT, 0L)?.takeIf { it > 0 }
            ?: System.currentTimeMillis()
        val total = intent?.getIntExtra(EXTRA_TOTAL, 1)?.coerceAtLeast(1) ?: 1
        val elapsed = ((System.currentTimeMillis() - createdAt) / 1000L).coerceAtLeast(0L)
        return GenerationIsland.State(
            runId = runId,
            title = title,
            detail = "正在生成 · 已用 ${formatElapsed(elapsed)}",
            shortText = "生成中",
            progress = 0,
            indeterminate = true,
            activeCount = 1,
            remaining = total,
            total = total,
            elapsedSec = elapsed,
            executing = true,
        )
    }

    private fun initialFromCache(): GenerationIsland.State? {
        // 优先用本轮刚从服务端确认的快照；磁盘缓存只作为兜底，避免冷启动旧状态误上岛。
        val freshActive = RunMonitor.state.value
            ?.takeIf { it.lastSuccessAt > 0L }
            ?.runs
            ?.filter { it.isActive }
            .orEmpty()
        if (freshActive.isNotEmpty()) return stateFor(freshActive)
        val active = WorkbenchStore.queue.orEmpty().filter { it.isActive }
        if (active.isEmpty()) return null
        return stateFor(active)
    }

    private fun requestStop() {
        if (stopping) return
        stopping = true
        job?.cancel()
        mainHandler.post {
            releaseLocks()
            GenerationIsland.finish(applicationContext)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
        }
    }

    private fun finishAndStop() {
        stopping = true
        job?.cancel()
        releaseLocks()
        GenerationIsland.finish(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    companion object {
        private const val TAG = "GenerationIslandService"
        @Volatile
        private var running = false
        private const val ACTION_STOP = "com.nanji.comfyworkbench.action.STOP_ISLAND"
        private const val EXTRA_RUN_ID = "island_run_id"
        private const val EXTRA_TITLE = "island_title"
        private const val EXTRA_STARTED_AT = "island_started_at"
        private const val EXTRA_TOTAL = "island_total"
        private val FINISHED_STATUSES = setOf("done", "error", "cancelled", "partial")

        /**
         * 提交生成成功后立即启动前台服务并显示首帧灵动岛。
         * 只用于刚由服务端返回 runId 的真实新任务，不读取冷启动磁盘缓存。
         */
        fun startForRun(
            context: Context,
            runId: String,
            templateName: String,
            startedAt: Long = System.currentTimeMillis(),
            total: Int = 1,
        ) {
            val app = context.applicationContext
            if (runId.isBlank()) return
            if (!GenerationIsland.isSupported(app)) return
            if (!Notifications.canNotify(app)) return
            if (!Settings(app).hasStoredSession()) return
            val intent = Intent(app, GenerationIslandService::class.java).apply {
                putExtra(EXTRA_RUN_ID, runId)
                putExtra(EXTRA_TITLE, templateName)
                putExtra(EXTRA_STARTED_AT, startedAt)
                putExtra(EXTRA_TOTAL, total.coerceAtLeast(1))
            }
            runCatching {
                ContextCompat.startForegroundService(app, intent)
            }.onFailure { Log.w(TAG, "startForRun failed: ${it.javaClass.simpleName}") }
        }

        /** 有经服务端确认的活跃任务时才启动；缓存/旧状态不触发，避免冷启动假岛。 */
        fun ensureStarted(context: Context) {
            val app = context.applicationContext
            if (running) return
            if (!GenerationIsland.isSupported(app)) return
            if (!Notifications.canNotify(app)) return
            if (!Settings(app).hasStoredSession()) return
            if (!RunMonitor.hasFreshActive()) return
            runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, GenerationIslandService::class.java),
                )
            }.onFailure { Log.w(TAG, "start failed: ${it.javaClass.simpleName}") }
        }

        /** 退出登录/切换账号/会话失效时立即撤下岛。 */
        fun stop(context: Context) {
            val app = context.applicationContext
            running = false
            runCatching { app.stopService(Intent(app, GenerationIslandService::class.java)) }
            GenerationIsland.finish(app)
        }

        private fun formatElapsed(seconds: Long): String {
            val s = seconds.coerceAtLeast(0)
            return "%02d:%02d".format(s / 60, s % 60)
        }
    }
}
