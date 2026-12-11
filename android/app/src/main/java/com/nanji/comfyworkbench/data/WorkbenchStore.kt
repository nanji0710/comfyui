package com.nanji.comfyworkbench.data

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState

/**
 * 进程内缓存（0.9.1 新增）。
 *
 * 背景：以前每个页面都在自己的 `remember` 里存数据，切页签 / 进工作流再返回时页面被销毁重建，
 * 数据全部丢失 → 每次都要重新走一遍网络（走 Tailscale 固定 IP 时尤其慢），表现为“转圈圈”。
 *
 * 这里把最近一次成功的数据留在进程里：
 *  - 页面一进来先用缓存**立即显示**，不再白屏转圈；
 *  - 数据超过 TTL 才在后台静默刷新（手动点「刷新」永远强制刷新）；
 *  - 顺带把列表滚动位置也存下来，切回来不会跳回顶部。
 *
 * 不持久化（App 重启就清空），也不含敏感内容（只有模板/图库/任务等元数据）。
 */
object WorkbenchStore {

    /** 各类数据的“新鲜期”，超过就在后台刷一次。 */
    const val TTL_TEMPLATES = 20_000L
    const val TTL_DETAIL = 5 * 60_000L
    const val TTL_GALLERY = 15_000L
    const val TTL_QUEUE = 3_000L
    const val TTL_ME = 30_000L
    const val TTL_ADMIN = 15_000L
    const val TTL_PROMPTS = 60_000L

    var templates: List<TemplateInfo>? = null
        private set
    var templatesAdmin: Boolean = false
        private set
    var templatesAt: Long = 0L
        private set

    private val details = HashMap<String, TemplateDetail>()

    var prompts: List<PromptItem>? = null
        private set
    var promptsAt: Long = 0L
        private set

    var gallery: List<GalleryRun>? = null
        private set
    var galleryAt: Long = 0L
        private set
    var favorites: Set<String>? = null
        private set

    var queue: List<QueueRun>? = null
        private set
    var queueAt: Long = 0L
        private set

    var me: Me? = null
        private set
    var meAt: Long = 0L
        private set

    var devices: List<DeviceInfo>? = null
        private set
    var tokens: List<TokenInfo>? = null
        private set
    var inviteLink: String = ""
        private set
    var adminTemplates: List<TemplateInfo>? = null
        private set
    var adminRuns: List<QueueRun>? = null
        private set
    var remote: RemoteInfo? = null
        private set
    var adminAt: Long = 0L
        private set

    // 滚动位置（同一时刻只有一个页面在用）
    val templatesScroll = LazyListState()
    val galleryScroll = LazyGridState()
    val queueScroll = LazyListState()
    val adminScroll = LazyListState()

    fun isStale(at: Long, ttl: Long): Boolean =
        at <= 0L || System.currentTimeMillis() - at > ttl

    fun detail(id: String): TemplateDetail? = details[id]

    fun saveTemplates(list: List<TemplateInfo>, admin: Boolean) {
        templates = list
        templatesAdmin = admin
        templatesAt = System.currentTimeMillis()
    }

    fun saveDetail(detail: TemplateDetail) {
        details[detail.id] = detail
    }

    fun savePrompts(list: List<PromptItem>) {
        prompts = list
        promptsAt = System.currentTimeMillis()
    }

    fun saveGallery(list: List<GalleryRun>, favs: Set<String>?) {
        gallery = list
        galleryAt = System.currentTimeMillis()
        if (favs != null) favorites = favs
    }

    fun saveQueue(list: List<QueueRun>) {
        queue = list
        queueAt = System.currentTimeMillis()
    }

    fun saveMe(value: Me) {
        me = value
        meAt = System.currentTimeMillis()
    }

    fun saveAdmin(
        devices: List<DeviceInfo>,
        tokens: List<TokenInfo>,
        inviteLink: String,
        templates: List<TemplateInfo>,
        runs: List<QueueRun>,
        remote: RemoteInfo?,
    ) {
        this.devices = devices
        this.tokens = tokens
        this.inviteLink = inviteLink
        this.adminTemplates = templates
        this.adminRuns = runs
        this.remote = remote
        adminAt = System.currentTimeMillis()
    }

    /** 换服务器 / 重新配对后必须清空，否则会显示上一台服务器的数据。 */
    fun clear() {
        templates = null
        templatesAdmin = false
        templatesAt = 0
        details.clear()
        prompts = null
        promptsAt = 0
        gallery = null
        galleryAt = 0
        favorites = null
        queue = null
        queueAt = 0
        me = null
        meAt = 0
        devices = null
        tokens = null
        inviteLink = ""
        adminTemplates = null
        adminRuns = null
        remote = null
        adminAt = 0
    }
}
