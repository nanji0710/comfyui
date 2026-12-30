package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import org.json.JSONArray
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 正在轮询的生成任务（按模板 id 记一条）。
 * App 被杀掉 / 切走页面后，重新进入同一个模板时用它恢复轮询、继续显示进度。
 */
data class ActiveRun(
    val runId: String,
    val templateId: String,
    val startedAt: Long,
    val prompt: String = "",
)

/**
 * 进程内 + 磁盘缓存（0.9.1 内存版 / 0.9.2 加磁盘持久化）。
 *
 * 背景：每个页面原来把数据存在自己的 `remember` 里，切页签 / 进工作流再返回时页面被销毁重建，
 * 数据全丢 → 每次重新走网络（走 Tailscale 中继时单程 RTT ~420ms），表现为“转圈圈”。
 *
 * 现在的策略：
 *  - 内存缓存：页面一进来立即渲染，超过 TTL 才后台静默刷新；
 *  - 磁盘缓存：App 被系统杀掉再打开也先显示上次的数据（再后台刷新），冷启动不白屏；
 *  - 换服务器 / 重新配对时 `clear()`，不会串台。
 */
object WorkbenchStore {

    const val TTL_TEMPLATES = 20_000L
    const val TTL_DETAIL = 5 * 60_000L
    const val TTL_GALLERY = 15_000L
    const val TTL_QUEUE = 3_000L
    const val TTL_ME = 30_000L
    const val TTL_ADMIN = 15_000L
    const val TTL_PROMPTS = 60_000L

    // v4：提示词库加了 kind / shared / updated_at，旧缓存里的「反向提示词」会被当成正向，直接弃用旧盘
    private const val PREFS = "wb_cache_v4"
    private const val KEY_SERVER = "server"
    private var prefs: SharedPreferences? = null

    /** 当前缓存对应的服务器 + 账号；每次落盘都写回去，避免 clear() 后下次启动又误判“换服务器”再清一次。 */
    private var server: String? = null

    /**
     * 账号/服务器世代号：clear() 时递增。所有异步请求在发起前记录它，
     * 回来时若世代已变化就丢弃结果，避免旧账号的在途响应回填到新账号缓存。
     */
    @Volatile
    var epoch: Long = 0L
        private set

    @Volatile
    var templates: List<TemplateInfo>? = null
        private set
    @Volatile
    var templatesAdmin: Boolean = false
        private set
    /** 本次进程内是否已向服务端确认过 templates；切页回来可立即复用，不必重新转圈。 */
    @Volatile
    var templatesConfirmed: Boolean = false
        private set
    @Volatile
    var templatesAt: Long = 0L
        private set

    private val details = ConcurrentHashMap<String, TemplateDetail>()

    @Volatile
    var prompts: List<PromptItem>? = null
        private set
    @Volatile
    var promptsAt: Long = 0L
        private set

    @Volatile
    var gallery: List<GalleryRun>? = null
        private set
    @Volatile
    var galleryAt: Long = 0L
        private set
    @Volatile
    var favorites: Set<String>? = null
        private set

    @Volatile
    var queue: List<QueueRun>? = null
        private set
    @Volatile
    var queueAt: Long = 0L
        private set

    /** 模板 id -> 正在跟踪的 run。和模板/队列缓存一起落盘，冷启动也能恢复。 */
    @Volatile
    var activeRuns: Map<String, ActiveRun> = emptyMap()
        private set

    /** 模板 id -> 表单草稿（参数值 / 随机种子开关 / 张数 / 专业模式），进程被杀后回来不丢输入。 */
    private val drafts = ConcurrentHashMap<String, JSONObject>()

    /** 模板 id -> 手机端记住的非提示词参数（select/number/bool 与随机种子模式），跨会话保留。 */
    private val savedParams = ConcurrentHashMap<String, JSONObject>()
    @Volatile
    private var lastTemplateId: String? = null

    /** 首页工作流手动排序（模板 id 列表）；未列出的模板按服务端顺序排在后面。 */
    @Volatile
    private var templateOrder: List<String> = emptyList()

    @Volatile
    var me: Me? = null
        private set
    @Volatile
    var meAt: Long = 0L
        private set

    @Volatile
    var adminTemplates: List<TemplateInfo>? = null
        private set
    @Volatile
    var adminRuns: List<QueueRun>? = null
        private set
    @Volatile
    var remote: RemoteInfo? = null
        private set
    @Volatile
    var adminAt: Long = 0L
        private set

    /** PC 运行状态（/api/status 原始 JSON，只在内存里，3 秒刷一次）。 */
    @Volatile
    var status: org.json.JSONObject? = null

    private val _cacheRevision = MutableStateFlow(0L)
    /** 后台缓存解析完成后递增；页面可据此把晚到的缓存补进界面。 */
    val cacheRevision: StateFlow<Long> = _cacheRevision.asStateFlow()

    val templatesScroll = LazyListState()
    val galleryScroll = LazyGridState()
    val queueScroll = LazyListState()
    val adminScroll = LazyListState()
    val promptScroll = LazyListState()

    data class LoadTicket(val key: String, val epoch: Long, val seq: Long)

    private val loadSeq = AtomicLong(0L)
    private val loadTickets = ConcurrentHashMap<String, Long>()

    /**
     * 按 (scope, 资源键) 领取请求票据：同一页面/调用方内的后发请求会让更早的票据失效，
     * 配合 epoch 保证旧账号/旧页面的迟到响应不会覆盖新响应。
     * scope 必须按页面/数据所有者隔离，否则 AppRoot 与首页会互相作废对方的模板/me 结果。
     */
    fun beginLoad(scope: String, key: String): LoadTicket {
        val mapKey = "$scope\u0000$key"
        val ticket = LoadTicket(mapKey, epoch, loadSeq.incrementAndGet())
        loadTickets[mapKey] = ticket.seq
        return ticket
    }

    fun acceptLoad(ticket: LoadTicket): Boolean =
        ticket.epoch == epoch && loadTickets[ticket.key] == ticket.seq

    fun isStale(at: Long, ttl: Long): Boolean =
        at <= 0L || System.currentTimeMillis() - at > ttl

    fun detail(id: String): TemplateDetail? {
        val list = templates
        if (list != null && list.none { it.id == id }) return null
        details[id]?.let { return it }
        // 冷启动后台解析尚未完成时按需读取单个详情，离线也能打开已缓存的模板。
        val sp = prefs ?: return null
        val raw = sp.getString("details", null) ?: return null
        return runCatching {
            JSONObject(raw).optJSONObject(id)?.let { parseDetail(it) }
        }.getOrNull()?.also { details[id] = it }
    }

    /* ───────────────── 读取磁盘缓存 ───────────────── */

    /** 在 Activity 启动、setContent 之前调用：把上次的数据装回内存，界面可以立刻渲染。 */
    @Synchronized
    fun load(context: Context, server: String) {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = sp
        // Activity 重建（配置变化等）时进程内已有服务端确认过的列表，直接保留，别退回磁盘旧数据。
        if (this.server == server && templatesConfirmed && templates != null) return
        this.server = server
        // 服务器或账号变了就丢弃旧缓存，避免串台
        if (sp.getString(KEY_SERVER, null) != server) {
            sp.edit().clear().putString(KEY_SERVER, server).apply()
            resetMemory()
            epoch += 1
            return
        }
        lastTemplateId = sp.getString("last_template", null)
        templateOrder = runCatching {
            val arr = JSONArray(sp.getString("template_order", "[]") ?: "[]")
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
        // 磁盘缓存只是上次运行的数据；本次进程仍需服务端确认后才能当作可用工作流。
        templatesConfirmed = false
        runCatching {
            sp.getString("templates", null)?.let { text ->
                val obj = JSONObject(text)
                templates = parseTemplates(obj.optJSONArray("list") ?: JSONArray())
                templatesAdmin = obj.optBoolean("admin")
                templatesAt = obj.optLong("at")
            }
            sp.getString("me", null)?.let { text ->
                val obj = JSONObject(text)
                me = Me(
                    admin = obj.optBoolean("admin"),
                    remaining = if (obj.isNull("remaining")) null else obj.optInt("remaining"),
                    expired = obj.optBoolean("expired"),
                    accountRole = obj.optString("account_role").takeIf { it.isNotBlank() },
                    accountUsername = obj.optString("account_username").takeIf { it.isNotBlank() },
                    passwordChangeRequired = obj.optBoolean("password_change_required"),
                )
                meAt = obj.optLong("at")
            }
            sp.getString("queue", null)?.let { text ->
                val obj = JSONObject(text)
                queue = parseQueue(obj.optJSONArray("list") ?: JSONArray())
                queueAt = obj.optLong("at")
            }
            sp.getString("active_runs", null)?.let { text ->
                val obj = JSONObject(text)
                activeRuns = buildMap {
                    obj.keys().forEach { templateId ->
                        runCatching {
                            val o = obj.getJSONObject(templateId)
                            val runId = o.optString("run_id")
                            if (runId.isNotBlank()) {
                                put(
                                    templateId,
                                    ActiveRun(
                                        runId = runId,
                                        templateId = o.optString("template_id", templateId),
                                        startedAt = o.optLong("started_at"),
                                        prompt = o.optString("prompt"),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            sp.getString("drafts", null)?.let { text ->
                val obj = runCatching { JSONObject(text) }.getOrNull()
                obj?.keys()?.forEach { id ->
                    runCatching { drafts[id] = obj.getJSONObject(id) }
                }
            }
            sp.getString("saved_params", null)?.let { text ->
                val obj = runCatching { JSONObject(text) }.getOrNull()
                obj?.keys()?.forEach { id ->
                    runCatching { savedParams[id] = obj.getJSONObject(id) }
                }
            }
        }
        // 词库/图库/模板详情通常体积最大，放到后台线程解析，避免冷启动主线程卡顿；
        // 解析完成后只在缓存没有被更新网络结果覆盖时回填。
        val promptsText = sp.getString("prompts", null)
        val galleryText = sp.getString("gallery", null)
        val detailsText = sp.getString("details", null)
        if (promptsText != null || galleryText != null || detailsText != null) {
            val loadEpoch = epoch
            Thread({
                synchronized(this@WorkbenchStore) {
                    if (loadEpoch != epoch) return@synchronized
                    runCatching {
                        promptsText?.let { text ->
                            val obj = JSONObject(text)
                            val at = obj.optLong("at")
                            if (prompts == null || promptsAt < at) {
                                prompts = parsePrompts(obj.optJSONArray("list") ?: JSONArray())
                                promptsAt = at
                            }
                        }
                        galleryText?.let { text ->
                            val obj = JSONObject(text)
                            val at = obj.optLong("at")
                            if (gallery == null || galleryAt < at) {
                                gallery = parseGallery(obj.optJSONArray("list") ?: JSONArray())
                                val favs = obj.optJSONArray("favorites")?.let { arr ->
                                    (0 until arr.length()).map { arr.getString(it) }.toSet()
                                }
                                if (favorites == null || galleryAt < at) favorites = favs
                                galleryAt = at
                            }
                        }
                        detailsText?.let { text ->
                            val obj = JSONObject(text)
                            obj.keys().forEach { id ->
                                if (!details.containsKey(id)) {
                                    runCatching { details[id] = parseDetail(obj.getJSONObject(id)) }
                                }
                            }
                        }
                    }
                    _cacheRevision.value += 1L
                }
            }, "wb-cache-load").apply { isDaemon = true; start() }
        }
    }

    private fun persist(key: String, value: JSONObject) {
        prefs?.edit()
            ?.putString(KEY_SERVER, server)
            ?.putString(key, value.toString())
            ?.apply()
    }

    /** 换服务器后调用：缓存已清，但把新地址记下来，下次启动不会又按“换了服务器”清一遍。 */
    @Synchronized
    fun setServer(value: String) {
        server = value
        prefs?.edit()?.putString(KEY_SERVER, value)?.apply()
    }

    /* ───────────────── 写入 ───────────────── */

    @Synchronized
    fun saveTemplates(list: List<TemplateInfo>, admin: Boolean) {
        templates = list
        templatesAdmin = admin
        templatesConfirmed = true
        templatesAt = System.currentTimeMillis()
        persist("templates", JSONObject().apply {
            put("at", templatesAt)
            put("admin", admin)
            put("list", templatesJson(list))
        })
        // 服务端列表是唯一权威：下线的模板不能再通过缓存的详情/草稿打开
        val allowed = list.map { it.id }.toSet()
        val removed = details.keys.filter { it !in allowed }
        if (removed.isNotEmpty()) {
            removed.forEach { id -> details.remove(id) }
            persistDetails()
        }
    }

    @Synchronized
    fun saveDetail(detail: TemplateDetail) {
        details[detail.id] = detail
        persistDetails()
    }

    @Synchronized
    fun removeDetail(id: String) {
        if (details.remove(id) != null) persistDetails()
    }

    @Synchronized
    fun templateRenamed(id: String, name: String) {
        templates = templates?.map { if (it.id == id) it.copy(name = name) else it }
        adminTemplates = adminTemplates?.map { if (it.id == id) it.copy(name = name) else it }
        templates?.let { persistTemplates() }
        details[id]?.let { cached ->
            details[id] = cached.copy(name = name)
            persistDetails()
        }
    }

    @Synchronized
    fun templateDeleted(id: String) {
        templates = templates?.filterNot { it.id == id }
        adminTemplates = adminTemplates?.filterNot { it.id == id }
        templates?.let { persistTemplates() }
        removeDetail(id)
    }

    private fun persistTemplates() {
        val list = templates ?: return
        persist("templates", JSONObject().apply {
            put("at", templatesAt)
            put("admin", templatesAdmin)
            put("list", templatesJson(list))
        })
    }

    private fun persistDetails() {
        val all = JSONObject()
        details.forEach { (id, value) -> all.put(id, detailJson(value)) }
        persist("details", all)
    }

    private fun persistDrafts() {
        val all = JSONObject()
        drafts.forEach { (id, value) -> all.put(id, value) }
        persist("drafts", all)
    }

    @Synchronized
    fun savePrompts(list: List<PromptItem>) {
        prompts = list
        promptsAt = System.currentTimeMillis()
        persist("prompts", JSONObject().apply {
            put("at", promptsAt)
            put("list", promptsJson(list))
        })
    }

    @Synchronized
    fun saveGallery(list: List<GalleryRun>, favs: Set<String>?) {
        gallery = list
        galleryAt = System.currentTimeMillis()
        if (favs != null) favorites = favs
        persist("gallery", JSONObject().apply {
            put("at", galleryAt)
            put("list", galleryJson(list))
            put("favorites", JSONArray(favorites?.toList() ?: emptyList<String>()))
        })
    }

    private fun persistSavedParams() {
        val all = JSONObject()
        savedParams.forEach { (id, value) -> all.put(id, value) }
        persist("saved_params", all)
    }

    /** 只更新收藏，绝不改写/清空作品列表缓存（gallery 为空时只更新内存收藏，不落盘覆盖旧作品）。 */
    @Synchronized
    fun updateFavorites(updated: Set<String>) {
        favorites = updated
        val current = gallery ?: return
        persist("gallery", JSONObject().apply {
            put("at", galleryAt)
            put("list", galleryJson(current))
            put("favorites", JSONArray(updated.toList()))
        })
    }

    @Synchronized
    fun saveQueue(list: List<QueueRun>, persistToDisk: Boolean = true) {
        queue = list
        queueAt = System.currentTimeMillis()
        if (!persistToDisk) return
        persist("queue", JSONObject().apply {
            put("at", queueAt)
            put("list", queueJson(list))
        })
    }

    fun activeRun(templateId: String): ActiveRun? = activeRuns[templateId]

    fun lastTemplate(): String? = lastTemplateId

    @Synchronized
    fun latestDraftTemplateId(): String? =
        drafts.entries.maxByOrNull { it.value.optLong("at", 0L) }?.key

    fun templateOrder(): List<String> = templateOrder

    @Synchronized
    fun saveTemplateOrder(ids: List<String>) {
        val clean = ids.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        templateOrder = clean
        val arr = JSONArray()
        clean.forEach { arr.put(it) }
        prefs?.edit()?.putString("template_order", arr.toString())?.apply()
    }

    fun rememberLastTemplate(templateId: String) {
        if (templateId.isBlank()) return
        lastTemplateId = templateId
        prefs?.edit()?.putString("last_template", templateId)?.apply()
    }

    /* ───────────────── 模板参数记忆（不含提示词/参考图） ───────────────── */

    @Synchronized
    fun savedParams(templateId: String): JSONObject? =
        savedParams[templateId]?.let { JSONObject(it.toString()) }

    @Synchronized
    fun saveParams(templateId: String, values: Map<String, Any?>, randomSeeds: Map<String, Boolean>) {
        if (templateId.isBlank()) return
        val valuesJson = JSONObject()
        values.forEach { (key, value) ->
            when (value) {
                is String -> valuesJson.put(key, value)
                is Boolean -> valuesJson.put(key, value)
                is Number -> if (value.toDouble().isFinite()) valuesJson.put(key, value) else Unit
                else -> Unit
            }
        }
        val seedsJson = JSONObject()
        randomSeeds.forEach { (key, value) -> seedsJson.put(key, value) }
        savedParams[templateId] = JSONObject().apply {
            put("values", valuesJson)
            put("random_seeds", seedsJson)
            put("at", System.currentTimeMillis())
        }
        persistSavedParams()
    }

    /* ───────────────── 表单草稿 ───────────────── */

    @Synchronized
    fun draft(templateId: String): JSONObject? = drafts[templateId]?.let { JSONObject(it.toString()) }

    @Synchronized
    fun saveDraft(
        templateId: String,
        values: Map<String, Any?>,
        randomSeeds: Map<String, Boolean>,
        batch: Int,
        pro: Boolean,
    ) {
        if (templateId.isBlank()) return
        val valuesJson = JSONObject()
        values.forEach { (key, value) ->
            when (value) {
                is String -> valuesJson.put(key, value)
                is Boolean -> valuesJson.put(key, value)
                is Number -> if (value.toDouble().isFinite()) valuesJson.put(key, value) else Unit
                else -> Unit
            }
        }
        val seedsJson = JSONObject()
        randomSeeds.forEach { (key, value) -> seedsJson.put(key, value) }
        val draft = JSONObject().apply {
            put("values", valuesJson)
            put("random_seeds", seedsJson)
            put("batch", batch)
            put("pro", pro)
            put("at", System.currentTimeMillis())
        }
        drafts[templateId] = draft
        val all = JSONObject()
        drafts.forEach { (id, value) -> all.put(id, value) }
        persist("drafts", all)
    }

    @Synchronized
    fun clearDraft(templateId: String) {
        if (drafts.remove(templateId) == null) return
        val all = JSONObject()
        drafts.forEach { (id, value) -> all.put(id, value) }
        persist("drafts", all)
    }

    /** 提交成功后立刻落盘：页面被销毁 / App 被杀，重新进模板还能接着轮询。 */
    @Synchronized
    fun saveActiveRun(
        runId: String,
        templateId: String,
        startedAt: Long = System.currentTimeMillis(),
        prompt: String = "",
    ) {
        activeRuns = activeRuns + (templateId to ActiveRun(runId, templateId, startedAt, prompt))
        persistActiveRuns()
    }

    @Synchronized
    fun clearActiveRun(templateId: String) {
        if (!activeRuns.containsKey(templateId)) return
        activeRuns = activeRuns - templateId
        persistActiveRuns()
    }

    private fun persistActiveRuns() {
        persist("active_runs", JSONObject().apply {
            activeRuns.forEach { (templateId, run) ->
                put(templateId, JSONObject().apply {
                    put("run_id", run.runId)
                    put("template_id", run.templateId)
                    put("started_at", run.startedAt)
                    put("prompt", run.prompt)
                })
            }
        })
    }

    @Synchronized
    fun saveMe(value: Me) {
        me = value
        meAt = System.currentTimeMillis()
        persist("me", JSONObject().apply {
            put("at", meAt)
            put("admin", value.admin)
            put("remaining", value.remaining ?: JSONObject.NULL)
            put("expired", value.expired)
            put("account_role", value.accountRole ?: "")
            put("account_username", value.accountUsername ?: "")
            put("password_change_required", value.passwordChangeRequired)
        })
    }

    @Synchronized
    fun saveAdmin(
        templates: List<TemplateInfo>,
        runs: List<QueueRun>,
        remote: RemoteInfo?,
    ) {
        this.adminTemplates = templates
        this.adminRuns = runs
        this.remote = remote
        adminAt = System.currentTimeMillis()
    }

    @Synchronized
    private fun resetMemory() {
        lastTemplateId = null
        templateOrder = emptyList()
        templates = null
        templatesAdmin = false
        templatesConfirmed = false
        templatesAt = 0
        details.clear()
        prompts = null
        promptsAt = 0
        gallery = null
        galleryAt = 0
        favorites = null
        queue = null
        queueAt = 0
        activeRuns = emptyMap()
        drafts.clear()
        savedParams.clear()
        me = null
        meAt = 0
        adminTemplates = null
        adminRuns = null
        remote = null
        adminAt = 0
        status = null
        loadTickets.clear()
    }

    @Synchronized
    fun clear() {
        epoch += 1
        resetMemory()
        // 保留当前服务器标记：缓存可以清空，但不该让下次启动误以为“换过服务器”
        prefs?.edit()?.clear()?.putString(KEY_SERVER, server)?.apply()
    }

    /* ───────────────── JSON 编解码 ───────────────── */

    private fun templatesJson(list: List<TemplateInfo>): JSONArray = JSONArray().apply {
        list.forEach { t ->
            put(JSONObject().apply {
                put("id", t.id)
                put("name", t.name)
                put("param_count", t.paramCount)
                put("updated_at", t.updatedAt)
                put("has_image", t.hasImage)
                put("has_text", t.hasText)
            })
        }
    }

    private fun parseTemplates(arr: JSONArray): List<TemplateInfo> = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        TemplateInfo(
            id = o.optString("id"),
            name = o.optString("name"),
            paramCount = o.optInt("param_count"),
            updatedAt = o.optDouble("updated_at", 0.0),
            hasImage = o.optBoolean("has_image", false),
            hasText = o.optBoolean("has_text", false),
        )
    }

    private fun promptsJson(list: List<PromptItem>): JSONArray = JSONArray().apply {
        list.forEach { p ->
            put(JSONObject().apply {
                put("id", p.id)
                put("text", p.text)
                put("label", p.label)
                put("template", p.template)
                put("kind", p.kind)
                put("shared", p.shared)
                put("disabled", p.disabled)
                put("created_at", p.createdAt)
                put("updated_at", p.updatedAt)
                put("category", p.category)
                put("category_label", p.categoryLabel)
                put("parent_id", p.parentId)
                put("themes", JSONArray(p.themes))
                put("themed", p.themed)
                put("category_locked", p.categoryLocked)
                p.canManage?.let { put("can_manage", it) } ?: put("can_manage", JSONObject.NULL)
            })
        }
    }

    private fun parsePrompts(arr: JSONArray): List<PromptItem> = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val created = o.optDouble("created_at", 0.0)
        val updated = o.optDouble("updated_at", 0.0)
        val themes = o.optJSONArray("themes")?.let { list ->
            (0 until list.length()).mapNotNull { k -> list.optString(k).takeIf { it.isNotBlank() } }
        } ?: emptyList()
        PromptItem(
            id = o.optString("id"),
            text = o.optString("text"),
            label = o.optString("label"),
            template = o.optString("template"),
            kind = o.optString("kind").takeIf { it.isNotBlank() && it != "null" } ?: "positive",
            shared = o.optBoolean("shared"),
            disabled = o.optBoolean("disabled", false),
            createdAt = created,
            updatedAt = updated.takeIf { it > 0.0 } ?: created,
            category = o.optString("category").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            categoryLabel = o.optString("category_label").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            parentId = o.optString("parent_id").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            categoryLocked = o.optBoolean("category_locked", false),
            canManage = if (o.has("can_manage") && !o.isNull("can_manage")) o.optBoolean("can_manage", false) else null,
            themes = themes,
            themed = o.optBoolean("themed", themes.isNotEmpty()),
        )
    }

    private fun imagesJson(images: List<ImageRef>): JSONArray = JSONArray().apply {
        images.forEach { img ->
            put(JSONObject().apply {
                put("filename", img.filename)
                put("subfolder", img.subfolder)
                put("type", img.type)
                // mtime 也要落盘：不存的话冷启动后图片 URL 少了 v= 版本号，会吃到同名旧图的缓存
                put("mtime", img.mtime)
            })
        }
    }

    private fun parseImages(arr: JSONArray?): List<ImageRef> =
        arr?.let { a -> (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            ImageRef(
                o.optString("filename"),
                o.optString("subfolder"),
                o.optString("type", "output"),
                o.optLong("mtime", 0L),
            )
        } } ?: emptyList()

    private fun galleryJson(list: List<GalleryRun>): JSONArray = JSONArray().apply {
        list.forEach { r ->
            put(JSONObject().apply {
                put("id", r.id)
                put("template_id", r.templateId)
                put("template_name", r.templateName)
                put("created_at", r.createdAt)
                put("images", imagesJson(r.images))
                put("prompt", r.prompt)
                put("negative", r.negative)
                put("params", JSONObject(r.params.mapValues { (_, v) -> v ?: JSONObject.NULL }))
            })
        }
    }

    private fun parseGallery(arr: JSONArray): List<GalleryRun> = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val paramsObj = o.optJSONObject("params")
        GalleryRun(
            id = o.optString("id"),
            templateId = o.optString("template_id"),
            templateName = o.optString("template_name"),
            createdAt = o.optDouble("created_at", 0.0),
            images = parseImages(o.optJSONArray("images")),
            prompt = o.optString("prompt"),
            negative = o.optString("negative"),
            params = paramsObj?.let { p ->
                buildMap { p.keys().forEach { k -> put(k, p.opt(k)) } }
            } ?: emptyMap(),
        )
    }

    private fun queueJson(list: List<QueueRun>): JSONArray = JSONArray().apply {
        list.forEach { r ->
            put(JSONObject().apply {
                put("id", r.id)
                put("template_id", r.templateId)
                put("template_name", r.templateName)
                put("status", r.status)
                put("created_at", r.createdAt)
                put("duration", r.duration ?: JSONObject.NULL)
                put("image_count", r.imageCount)
                put("batch", r.batch)
                put("remaining", r.remaining)
                put("executing", r.executing)
                put("progress", r.progress)
                put("phase", r.phase)
                put("error", r.error ?: JSONObject.NULL)
                put("addr", r.addr)
            })
        }
    }

    private fun parseQueue(arr: JSONArray): List<QueueRun> = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        QueueRun(
            id = o.optString("id"),
            templateId = o.optString("template_id"),
            templateName = o.optString("template_name"),
            status = o.optString("status"),
            createdAt = o.optDouble("created_at", 0.0),
            duration = if (o.isNull("duration")) null else o.optDouble("duration"),
            imageCount = o.optInt("image_count"),
            batch = o.optInt("batch", 0),
            error = if (o.isNull("error")) null else o.optString("error"),
            addr = o.optString("addr"),
            remaining = o.optInt("remaining", -1),
            executing = o.optBoolean("executing", true),
            progress = o.optInt("progress", -1),
            phase = o.optString("phase"),
        )
    }

    private fun detailJson(d: TemplateDetail): JSONObject = JSONObject().apply {
        put("id", d.id)
        put("name", d.name)
        put("source", d.source ?: JSONObject.NULL)
        put("params", JSONArray().apply {
            d.params.forEach { p ->
                put(JSONObject().apply {
                    put("key", p.key)
                    put("label", p.label)
                    put("type", p.type)
                    put("default", p.default ?: JSONObject.NULL)
                    put("min", p.min ?: JSONObject.NULL)
                    put("max", p.max ?: JSONObject.NULL)
                    put("step", p.step ?: JSONObject.NULL)
                    put("options", JSONArray(p.options))
                    put("option_notes", JSONObject().apply { p.optionNotes.forEach { (k, v) -> put(k, v) } })
                    put("multiline", p.multiline)
                    put("integer", p.integer)
                    put("random", p.random)
                })
            }
        })
    }

    private fun parseDetail(o: JSONObject): TemplateDetail {
        val paramsArr = o.optJSONArray("params") ?: JSONArray()
        val specs = (0 until paramsArr.length()).map { i ->
            val p = paramsArr.getJSONObject(i)
            ParamSpec(
                key = p.optString("key"),
                label = p.optString("label"),
                type = p.optString("type", "text"),
                default = p.opt("default").takeUnless { it == JSONObject.NULL },
                min = if (p.isNull("min")) null else p.optDouble("min"),
                max = if (p.isNull("max")) null else p.optDouble("max"),
                step = if (p.isNull("step")) null else p.optDouble("step"),
                options = p.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                optionNotes = parseOptionNotes(p.optJSONObject("option_notes")),
                multiline = p.optBoolean("multiline"),
                integer = p.optBoolean("integer"),
                random = inferParamRandom(p, p.optString("key"), p.optString("input")),
            )
        }
        return TemplateDetail(
            id = o.optString("id"),
            name = o.optString("name"),
            params = specs,
            source = if (o.isNull("source")) null else o.optString("source"),
        )
    }
}
