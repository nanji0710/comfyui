package com.nanji.comfyworkbench.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 统一任务轮询器：首页实况卡片、任务页、作品页、灵动岛服务共用同一份 `/api/runs` 状态。
 *
 * - 只有一个后台轮询循环（活跃任务存在时 1 秒一次），避免各页面和服务各拉一份；
 * - 失败时保留最后一次状态并标记 reconnecting，恢复后自动清掉；
 * - 没有活跃任务时循环自动结束，不常驻耗电。
 */
object RunMonitor {
    data class Snapshot(
        val runs: List<QueueRun>,
        val updatedAt: Long,
        val reconnecting: Boolean = false,
        val lastSuccessAt: Long = 0L,
        val sessionExpired: Boolean = false,
    )

    private const val POLL_ACTIVE_MS = 1000L
    private const val FETCH_CONNECT_MS = 3500
    private const val FETCH_READ_MS = 6000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<Snapshot?>(null)
    val state: StateFlow<Snapshot?> = _state.asStateFlow()
    private val fetchLock = Mutex()
    private val lock = Any()

    private var context: Context? = null
    private var settings: Settings? = null
    private var api: WorkbenchApi? = null
    private var loopJob: Job? = null
    private val watchers = mutableSetOf<String>()
    @Volatile
    private var appForeground = false
    @Volatile
    private var serviceActive = false
    private var lastPersistSignature = ""
    private var lastPersistAt = 0L
    @Volatile
    private var lastSuccessAt = 0L
    @Volatile
    private var failureCount = 0
    @Volatile
    private var generation = 0L

    fun init(context: Context, settings: Settings = Settings(context.applicationContext)) {
        synchronized(lock) {
            this.context = context.applicationContext
            val settingsChanged = this.settings !== settings
            this.settings = settings
            if (api == null || settingsChanged) api = WorkbenchApi(settings)
            if (_state.value == null) {
                val cached = WorkbenchStore.queue.orEmpty()
                _state.value = Snapshot(cached, WorkbenchStore.queueAt, false, 0L)
            }
        }
    }

    fun watch(tag: String) {
        synchronized(lock) { watchers.add(tag) }
        if (hasActive()) ensureLoopIfAllowed()
    }

    fun unwatch(tag: String) {
        synchronized(lock) { watchers.remove(tag) }
        if (!canLoop()) stopLoopIfRunning()
    }

    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
        if (foreground) {
            if (hasActive()) ensureLoop() else ensureLoopIfAllowed()
        } else if (!canLoop()) {
            stopLoopIfRunning()
        }
    }

    fun setServiceActive(active: Boolean) {
        serviceActive = active
        if (active) {
            ensureLoop()
        } else if (!canLoop()) {
            stopLoopIfRunning()
        }
    }

    /** 退出登录 / 切换账号 / 换服务器时清空状态并停掉轮询。 */
    fun reset() {
        synchronized(lock) {
            generation += 1
            loopJob?.cancel()
            loopJob = null
            lastPersistSignature = ""
            lastPersistAt = 0L
            lastSuccessAt = 0L
            failureCount = 0
            _state.value = Snapshot(emptyList(), 0L, false, 0L)
        }
    }

    /**
     * 手动刷新/提交后调用：立即拉一次并更新所有观察者。
     *
     * @param minIntervalMs > 0 时，若刚成功刷新过则直接复用当前快照，避免多个页面/启动流程重复打同一接口。
     */
    suspend fun refreshNow(minIntervalMs: Long = 0L): List<QueueRun>? {
        val expectedGeneration = generation
        val expectedEpoch = WorkbenchStore.epoch
        // 在 fetchLock 内再判断一次新鲜度：两个页面同时冷启动刷新时，后到的那个直接复用前一个结果。
        val (fetched, result) = fetchSliding(minIntervalMs)
        if (expectedGeneration != generation || expectedEpoch != WorkbenchStore.epoch) return null
        val runs = result.getOrNull()
        if (!fetched) {
            if (runs?.any { it.isActive } == true) ensureLoopIfAllowed()
            return runs
        }
        if (runs != null) {
            apply(runs, expectedGeneration, expectedEpoch)
            if (runs.any { it.isActive }) ensureLoopIfAllowed()
        } else {
            noteFailure(result.exceptionOrNull())
        }
        return runs
    }

    /** 灵动岛服务启动时调用，确保轮询循环在跑。 */
    fun ensurePolling() {
        ensureLoop()
    }

    /**
     * 本轮进程里网络刚确认过存在活跃任务。
     * 冷启动磁盘缓存（lastSuccessAt == 0）和过期快照不算，避免无任务时误弹灵动岛。
     */
    fun hasFreshActive(maxAgeMs: Long = 10_000L): Boolean {
        val snapshot = _state.value ?: return false
        if (snapshot.lastSuccessAt <= 0L) return false
        if (System.currentTimeMillis() - snapshot.lastSuccessAt > maxAgeMs) return false
        return snapshot.runs.any { it.isActive }
    }

    private fun hasActive(): Boolean = _state.value?.runs?.any { it.isActive } == true

    private fun canLoop(): Boolean =
        serviceActive || (appForeground && synchronized(lock) { watchers.isNotEmpty() })

    private fun ensureLoopIfAllowed() {
        if (canLoop()) ensureLoop()
    }

    private fun ensureLoop() {
        synchronized(lock) {
            if (loopJob?.isActive == true) return
            loopJob = scope.launch { loop() }
        }
    }

    private fun stopLoopIfRunning() {
        synchronized(lock) {
            loopJob?.cancel()
            loopJob = null
        }
    }

    private fun noteFailure(error: Throwable?) {
        if (error is CancellationException) throw error
        failureCount += 1
        if ((error as? ApiException)?.code == 401) {
            _state.update { it?.copy(sessionExpired = true) }
            return
        }
        if (failureCount >= 2 &&
            (_state.value?.runs?.any { it.isActive } == true || serviceActive)
        ) {
            markReconnecting()
        }
    }

    private fun markReconnecting() {
        _state.update { snapshot -> snapshot?.copy(reconnecting = true) }
    }

    private fun apply(
        runs: List<QueueRun>,
        expectedGeneration: Long = generation,
        expectedEpoch: Long = WorkbenchStore.epoch,
    ) {
        // 与 reset() 互斥：网络返回、状态更新与落盘之间若切换账号/退出登录，旧账号快照必须整体丢弃。
        synchronized(lock) {
            if (expectedGeneration != generation || expectedEpoch != WorkbenchStore.epoch) return
            val now = System.currentTimeMillis()
            lastSuccessAt = now
            failureCount = 0
            val previous = _state.value
            // 进度如实使用服务端返回值：阶段加权后可能回落，不再做客户端只增不减合并。
            _state.value = Snapshot(runs, now, false, lastSuccessAt, false)
            // 进度步数每秒都在变，不能每步都写盘；状态/剩余张数变化立即落盘，纯进度变化最多 5 秒写一次。
            val signature = runs.joinToString("|") {
                "${it.id}:${it.status}:${it.batch}:${it.remaining}:${it.imageCount}:${it.executing}:${it.phase}"
            }
            val persist = signature != lastPersistSignature ||
                now - lastPersistAt > 5000L ||
                previous?.runs?.map { it.id } != runs.map { it.id }
            if (persist) {
                lastPersistSignature = signature
                lastPersistAt = now
            }
            WorkbenchStore.saveQueue(runs, persist)
        }
    }

    private suspend fun fetchOnce(): Result<List<QueueRun>> = fetchLock.withLock {
        fetchNetwork()
    }

    private suspend fun fetchSliding(minIntervalMs: Long): Pair<Boolean, Result<List<QueueRun>>> =
        fetchLock.withLock {
            if (minIntervalMs > 0 && lastSuccessAt > 0 && _state.value != null &&
                System.currentTimeMillis() - lastSuccessAt < minIntervalMs
            ) {
                return@withLock false to Result.success(_state.value?.runs.orEmpty())
            }
            true to fetchNetwork()
        }

    private suspend fun fetchNetwork(): Result<List<QueueRun>> {
        val ctx = context
        val settings = settings
        val api = api
        if (ctx == null || settings == null || api == null) {
            return Result.failure(IllegalStateException("RunMonitor 未初始化"))
        }
        if (Endpoints.activeBase(settings).isBlank() &&
            System.currentTimeMillis() - Endpoints.lastResolvedAt > 10_000
        ) {
            runCatching { Endpoints.resolve(ctx, settings) }
        }
        val epoch = WorkbenchStore.epoch
        val result = runCatching {
            api.runs(100, connectTimeoutMs = FETCH_CONNECT_MS, readTimeoutMs = FETCH_READ_MS)
        }
        if (WorkbenchStore.epoch != epoch) {
            return Result.failure(ApiException("账号已切换", 0, "stale_epoch"))
        }
        return result
    }

    private suspend fun loop() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (currentCoroutineContext().isActive) {
                if (!canLoop()) break
                val expectedGeneration = generation
                val expectedEpoch = WorkbenchStore.epoch
                val result = fetchOnce()
                if (expectedGeneration != generation || expectedEpoch != WorkbenchStore.epoch) break
                val runs = result.getOrNull()
                if (runs != null) {
                    apply(runs, expectedGeneration, expectedEpoch)
                    if (runs.none { it.isActive }) break
                    delay(POLL_ACTIVE_MS)
                } else {
                    val error = result.exceptionOrNull()
                    noteFailure(error)
                    if ((error as? ApiException)?.code == 401) break
                    if (!canLoop()) break
                    val failures = failureCount
                    delay(
                        when {
                            failures <= 2 -> 1000L
                            failures <= 5 -> 2000L
                            else -> 3000L
                        },
                    )
                }
            }
        } finally {
            synchronized(lock) {
                if (loopJob === myJob) loopJob = null
            }
        }
    }
}
