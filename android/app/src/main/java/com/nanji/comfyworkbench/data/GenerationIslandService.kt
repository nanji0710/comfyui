package com.nanji.comfyworkbench.data

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Handler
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
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        GenerationIsland.ensureChannel(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finishAndStop()
            return START_NOT_STICKY
        }
        // 已经在前台运行：不要用旧缓存重置当前进度，只需保持服务活着。
        if (job?.isActive == true) return START_NOT_STICKY
        stopping = false
        val initial = initialFromCache() ?: GenerationIsland.State()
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
        if (job?.isActive != true) {
            job = scope.launch { monitor() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        GenerationIsland.finish(applicationContext)
        super.onDestroy()
    }

    private suspend fun monitor() {
        val ctx = applicationContext
        val settings = Settings(ctx)
        val api = WorkbenchApi(settings)
        var lastActive: Map<String, QueueRun> = emptyMap()
        var failures = 0
        while (currentCoroutineContext().isActive && !stopping) {
            if (settings.sessionToken.isBlank()) {
                requestStop()
                return
            }
            if (Endpoints.activeBase(settings).isBlank() &&
                System.currentTimeMillis() - Endpoints.lastResolvedAt > 10_000
            ) {
                runCatching { Endpoints.resolve(ctx, settings) }
            }
            val result = runCatching { api.runs(20) }
            if (result.isFailure) {
                val error = result.exceptionOrNull()
                if ((error as? ApiException)?.code == 401) {
                    requestStop()
                    return
                }
                failures += 1
                if (failures >= 8) {
                    requestStop()
                    return
                }
                delay(1500)
                continue
            }
            failures = 0
            val runs = result.getOrThrow()
            // 上一轮还在跑、这一轮已经结束的任务：补发一次完成/失败通知（页面轮询也会发，已去重）。
            for ((id, _) in lastActive) {
                val now = runs.firstOrNull { it.id == id } ?: continue
                if (!now.isActive && now.status in FINISHED_STATUSES) {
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
            val finishedNow = lastActive.keys
                .mapNotNull { id -> runs.firstOrNull { it.id == id } }
                .filter { !it.isActive && it.status in FINISHED_STATUSES }
            lastActive = active.associateBy { it.id }
            if (active.isEmpty()) {
                // 生成刚结束时先短暂显示完成态，避免系统/页面在收尾间隙把岛切成「排队中」。
                val finished = finishedNow.firstOrNull()
                if (finished != null) {
                    GenerationIsland.publish(ctx, completionState(finished))
                    delay(2200)
                    // 展示完成态的间隙里可能又提交了新任务：有活跃任务就继续监控，不撤岛。
                    val after = runCatching { api.runs(20) }.getOrNull()
                    val activeAfter = after.orEmpty().filter { it.isActive }
                    if (activeAfter.isNotEmpty()) {
                        lastActive = activeAfter.associateBy { it.id }
                        GenerationIsland.publish(ctx, stateFor(activeAfter))
                        delay(1500)
                        continue
                    }
                }
                requestStop()
                return
            }
            GenerationIsland.publish(ctx, stateFor(active))
            delay(1500)
        }
    }

    private fun stateFor(active: List<QueueRun>): GenerationIsland.State {
        val anyExecuting = active.any { it.isActuallyGenerating }
        val primary = active.firstOrNull { it.isActuallyGenerating }
            ?: active.firstOrNull { it.status == "running" }
            ?: active.first()
        val total = primary.totalCount.coerceAtLeast(1)
        val remaining = primary.remainingCount.coerceIn(0, total)
        val done = (total - remaining).coerceIn(0, total)
        val progress = if (total > 0) done * 100 / total else 0
        // status=running 但 executing=false 且没有其他任务在跑，通常是 ComfyUI 已出图、
        // workbench 还在收尾写 history 的 1~2 秒间隙：不能误报成「排队中」。
        val busy = primary.isActuallyGenerating || (primary.status == "running" && !anyExecuting)
        val elapsed = (System.currentTimeMillis() / 1000.0 - primary.createdAt).coerceAtLeast(0.0).toLong()
        val totalRemaining = active.sumOf { it.remainingCount }
        val detail = when {
            active.size > 1 -> {
                val verb = if (anyExecuting) "正在生成" else "排队中"
                "$verb · ${active.size} 个任务 · 剩余 $totalRemaining 张"
            }
            busy && remaining == 0 -> "生成完成，正在保存结果…"
            busy && total > 1 -> "正在生成 · 已完成 $done/$total · 剩余 $remaining 张 · 已用 ${formatElapsed(elapsed)}"
            busy -> "正在生成 · 已用 ${formatElapsed(elapsed)}"
            else -> "排队中 · 共 $total 张"
        }
        val indeterminate = busy && total <= 1 && remaining > 0
        val shortText = when {
            busy && remaining == 0 -> "即将完成"
            indeterminate -> "生成中"
            active.size > 1 -> "${active.size}个任务"
            busy -> "$done/$total"
            else -> "排队中"
        }
        return GenerationIsland.State(
            runId = primary.id,
            title = primary.templateName.ifBlank { "像素光束" },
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
        val cancelled = run.status == "cancelled"
        val shortText = when {
            done -> "已完成"
            cancelled -> "已取消"
            else -> "生成失败"
        }
        val detail = when {
            done -> "生成完成 · 共 ${run.imageCount.coerceAtLeast(1)} 张 · 耗时 ${formatElapsed(elapsed)}"
            cancelled -> "已取消 · 耗时 ${formatElapsed(elapsed)}"
            else -> run.error?.trim()?.take(60).orEmpty().ifBlank { "生成失败" }
        }
        return GenerationIsland.State(
            runId = run.id,
            title = run.templateName.ifBlank { "像素光束" },
            detail = detail,
            shortText = shortText,
            progress = if (done) 100 else 0,
            indeterminate = false,
            activeCount = 0,
            remaining = 0,
            total = run.totalCount,
            elapsedSec = elapsed,
            executing = false,
        )
    }

    private fun initialFromCache(): GenerationIsland.State? {
        val active = WorkbenchStore.queue.orEmpty().filter { it.isActive }
        if (active.isEmpty()) return null
        return stateFor(active)
    }

    private fun requestStop() {
        if (stopping) return
        stopping = true
        job?.cancel()
        mainHandler.post {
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
        private const val ACTION_STOP = "com.nanji.comfyworkbench.action.STOP_ISLAND"
        private val FINISHED_STATUSES = setOf("done", "error", "cancelled", "partial")

        /** 有生成任务时启动；没有灵动岛能力、无通知权限或未登录时什么都不做。 */
        fun ensureStarted(context: Context) {
            val app = context.applicationContext
            if (!GenerationIsland.isSupported(app)) return
            if (!Notifications.canNotify(app)) return
            if (!Settings(app).hasStoredSession()) return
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
            runCatching { app.stopService(Intent(app, GenerationIslandService::class.java)) }
            GenerationIsland.finish(app)
        }

        private fun formatElapsed(seconds: Long): String {
            val s = seconds.coerceAtLeast(0)
            return "%02d:%02d".format(s / 60, s % 60)
        }
    }
}
