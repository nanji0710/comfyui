package com.nanji.comfyworkbench.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection

data class ImageRef(
    val filename: String,
    val subfolder: String,
    val type: String,
    /** 源图 mtime（秒）：同名文件被重写时当缓存版本号，否则 App 会一直显示旧图 */
    val mtime: Long = 0,
)

data class TemplateInfo(
    val id: String,
    val name: String,
    val paramCount: Int,
    val updatedAt: Double,
    /** 服务端 manifest 是否包含参考图/图片输入（来自发布的工作流，不按工作流名猜） */
    val hasImage: Boolean = false,
    /** 服务端 manifest 是否包含提示词文本输入 */
    val hasText: Boolean = false,
)

data class ParamSpec(
    val key: String,
    val label: String,
    val type: String,
    val default: Any?,
    val min: Double?,
    val max: Double?,
    val step: Double?,
    val options: List<String>,
    val multiline: Boolean,
    val integer: Boolean,
    /** 种子类参数：每次生成应该换一个随机值（manifest 里的 random） */
    val random: Boolean = false,
    /** 下拉选项的中文释义（manifest 里的 option_notes，键为选项原始值） */
    val optionNotes: Map<String, String> = emptyMap(),
)

/** 解析 manifest 的 option_notes（选项 -> 中文释义），忽略空值。 */
internal fun parseOptionNotes(json: JSONObject?): Map<String, String> {
    if (json == null) return emptyMap()
    val out = LinkedHashMap<String, String>()
    val keys = json.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val note = json.optString(key).trim()
        if (key.isNotBlank() && note.isNotEmpty()) out[key] = note
    }
    return out
}

data class TemplateDetail(
    val id: String,
    val name: String,
    val params: List<ParamSpec>,
    val source: String?,
)

data class RunItem(
    val index: Int,
    val status: String,
    val error: String?,
    val images: List<ImageRef>,
)

data class RunInfo(
    val id: String,
    val templateId: String = "",
    val templateName: String,
    val status: String,
    val items: List<RunItem>,
    /** 提交时保存的参数（包含正/反向提示词）：从任务页重进时用来恢复提示词展示。 */
    val params: Map<String, Any?> = emptyMap(),
    /** 服务端推送的真实进度 0~100；-1 表示暂无数据。 */
    val progress: Int = -1,
    val createdAt: Double = 0.0,
)

/** 作品页一页数据：nextBefore 为空表示没有更早的作品了。 */
data class GalleryPage(
    val runs: List<GalleryRun>,
    val nextBefore: Double? = null,
    val nextBeforeId: String = "",
)

data class GalleryRun(
    val id: String,
    val templateId: String,
    val templateName: String,
    val createdAt: Double,
    val images: List<ImageRef>,
    val prompt: String,
    val negative: String,
    val params: Map<String, Any?>,
)

/** 队列页一行：一次生成任务（/api/runs）。 */
data class QueueRun(
    val id: String,
    val templateId: String = "",
    val templateName: String,
    val status: String,
    val createdAt: Double,
    val duration: Double?,
    val imageCount: Int,
    /** 提交时选择的张数（batch）；进行中任务用它显示总数，imageCount 只有出图后才增长。 */
    val batch: Int = 0,
    val error: String?,
    val addr: String = "",
    /** 服务端实时计算的剩余待生成张数；-1 表示旧服务端未返回，按 batch - imageCount 兜底。 */
    val remaining: Int = -1,
    /** 是否真的有 prompt 在 ComfyUI 的 queue_running 中执行；旧服务端未返回时按 running 兜底。 */
    val executing: Boolean = true,
    /** ComfyUI 实际采样步数换算的整体进度 0~100；-1 表示暂无数据。 */
    val progress: Int = -1,
    /**
     * 服务端下发的精确阶段：queued（ComfyUI 队列等待）/ running（占用显卡或提交中）/
     * finishing（本批跑完、正在保存结果落库）。旧服务端可能为空，客户端按兼容规则兜底。
     */
    val phase: String = "",
) {
    val isActive: Boolean
        get() = status == "queued" || status == "running"

    private val serverPhase: String?
        get() = phase.takeIf { it.isNotBlank() }

    /** 真正占用显卡执行中；多个工作流同时提交时只有其中一个为 true。 */
    val isActuallyGenerating: Boolean
        get() = when (serverPhase) {
            null -> status == "running" && executing
            else -> serverPhase == "running"
        }

    /** 在排队等待显卡：服务端 phase=queued；旧服务端按 executing/progress 兼容推断。 */
    val isWaitingInQueue: Boolean
        get() = when (serverPhase) {
            null -> status == "queued" ||
                (status == "running" && !executing && imageCount == 0 && progress !in 1..100)
            else -> serverPhase == "queued"
        }

    /** 本批已跑完/进度 100，正在保存生成结果。 */
    val isFinishing: Boolean
        get() = when (serverPhase) {
            null -> status == "running" && (remainingCount == 0 || progress >= 100)
            else -> serverPhase == "finishing"
        }

    /** 用于状态胶囊/图标：running/finishing 统一按运行中展示，只有 phase=queued 才是排队中。 */
    val displayStatus: String
        get() = when (serverPhase) {
            null -> if (isWaitingInQueue) "queued" else status
            "finishing" -> "running"
            else -> serverPhase ?: status
        }

    val totalCount: Int
        get() = if (isActive && batch > 0) batch else imageCount.coerceAtLeast(1)

    val remainingCount: Int
        get() = when {
            !isActive -> 0
            remaining >= 0 -> remaining
            batch > 0 -> (batch - imageCount).coerceAtLeast(0)
            else -> 0
        }
}

/**
 * 提示词库一条。
 *
 * kind 区分正向 / 反向（服务端老数据没有这个字段时按正向兜底）；
 * shared 表示所有账号可见，只有管理员能设成 true；
 * label 为空时用正文前几个字当标题。
 */
data class PromptItem(
    val id: String,
    val text: String,
    val label: String,
    val template: String,
    val kind: String = "positive",
    val shared: Boolean = false,
    val disabled: Boolean = false,
    val createdAt: Double = 0.0,
    val updatedAt: Double = 0.0,
    /** 正向提示词分类 key（character / clothing / ...）；反向提示词为空。 */
    val category: String = "",
    val categoryLabel: String = "",
    /** 用户手动纠正过分类时服务端锁定，自动重分类不会再覆盖。 */
    val categoryLocked: Boolean = false,
    /** 兼容旧接口保留的字段；现在正向提示词只保存分类片段，不再保留完整原文。 */
    val parentId: String = "",
    /** 当前登录账号能否编辑/删除/批量操作这条提示词（服务端按 owner/admin 计算）。 */
    val canManage: Boolean? = null,
    /** 本地 Ollama 自动划分的主题标签（最多 3 个）。 */
    val themes: List<String> = emptyList(),
    /** 是否已经完成主题分类（失败/待分类为 false）。 */
    val themed: Boolean = false,
) {
    val title: String
        get() = label.ifBlank { text.replace("\n", " ").take(14) }

    /** 反向提示词：列表分组 / 筛选都按它判断。 */
    val isNegative: Boolean
        get() = kind.equals("negative", ignoreCase = true)

    /** 正向提示词都会按分类拆成片段；没有有效分类的正向旧数据视为未分类片段。 */
    val isFragment: Boolean
        get() = !isNegative

    val categoryTitle: String
        get() = categoryLabel.ifBlank { PromptCategories.label(category) }
}

data class XhhPost(
    val id: String,
    val title: String,
    val author: String,
    val avatar: String,
    val createdAt: Long,
    val url: String,
    val imageCount: Int = 0,
    val description: String = "",
    val topics: List<String> = emptyList(),
)

data class XhhFeedPage(
    val posts: List<XhhPost>,
    val cursor: String = "",
    val hasMore: Boolean = true,
)

data class XhhExtractResult(
    val post: XhhPost,
    val positive: String,
    val negative: String,
    val method: String = "",
)

data class XhhQrStart(
    val loggedIn: Boolean = false,
    val image: String = "",
    val qrId: String = "",
    val expiresIn: Int = 120,
)

data class XhhQrPoll(
    val status: String,
    val error: String = "",
)

data class Me(
    val admin: Boolean,
    val remaining: Int?,
    val expired: Boolean,
    /** 账号本身的角色（admin / user）：管理权限只由账号角色决定，与线路无关。 */
    val accountRole: String? = null,
    val accountUsername: String? = null,
    /** 首次登录（初始管理员密码）必须改密后才能使用其它接口。 */
    val passwordChangeRequired: Boolean = false,
) {
    val isAdminAccount: Boolean
        get() = admin || accountRole.equals("admin", ignoreCase = true)
}

data class AccountInfo(
    val id: String,
    val username: String,
    val role: String,
    val templates: List<String>?,
    val disabled: Boolean,
    val lastLogin: Double?,
    val sessions: Int = 0,
)


data class LoginResult(
    val account: JSONObject?,
    val passwordChangeRequired: Boolean = false,
)

data class RemoteInfo(
    val status: String,
    val url: String,
    val provider: String,
    val error: String,
    val enableUrl: String,
)

class ApiException(message: String, val code: Int = 0, val errorCode: String = "") : IOException(message)

data class PromptSaveResult(
    val prompt: PromptItem?,
    val saved: Int = 0,
    val skipped: Int = 0,
    val duplicate: Boolean = false,
)

/** 主题搭配包里的一个候选提示词片段。 */
data class PromptPackItem(
    val id: String = "",
    val text: String,
)

/** 主题搭配包按九大分类组织的一组候选片段；抽卡时每个非空分类随机出一条。 */
data class PromptPackSlot(
    val category: String,
    val label: String,
    val items: List<PromptPackItem>,
)

/** 主题搭配包：一整套互相协调的人物 / 服装 / 场景 / 镜头等候选集合。 */
data class PromptPack(
    val id: String,
    val name: String,
    val description: String = "",
    val template: String = "",
    val owner: String = "",
    val shared: Boolean = false,
    val slots: List<PromptPackSlot> = emptyList(),
    val supplements: List<String> = emptyList(),
    val canManage: Boolean? = null,
    val createdAt: Double = 0.0,
    val updatedAt: Double = 0.0,
) {
    fun slotTexts(): Map<String, List<String>> =
        slots.associate { slot -> slot.category to slot.items.map { it.text } }
}

/** 词库自动主题：直接按已分类的提示词主题抽卡，无需先手动保存搭配包。 */
data class PromptThemeOption(
    val label: String,
    val count: Int = 0,
    val categories: List<String> = emptyList(),
)

data class PromptPackCatalog(
    val packs: List<PromptPack> = emptyList(),
    val themes: List<PromptThemeOption> = emptyList(),
)

/** 一次主题抽卡实际抽中的分类片段。 */
data class PromptDrawnItem(
    val category: String,
    val label: String,
    val text: String,
    val id: String = "",
)

data class PromptDrawResult(
    val pack: PromptPack?,
    val items: List<PromptDrawnItem> = emptyList(),
    val supplements: List<String> = emptyList(),
    val positive: String = "",
    val theme: String = "",
)

/** Ollama 按九大分类扩写后返回的一条分类提示词。 */
data class ExpandCategory(
    val key: String,
    val label: String,
    val text: String,
)

/** 图片反推扩写结果：按分类整理好的提示词 + 可直接用于生成的合成提示词。 */
data class ExpandResult(
    val prompt: String,
    val categories: List<ExpandCategory> = emptyList(),
)

/**
 * 老版本缓存里没有 `random` 字段（升级前存的 TemplateDetail），
 * 这时按 key / input 名字兜底判断：种子类参数必须默认随机，否则一批 4 张会全命中缓存。
 */
internal fun inferParamRandom(obj: JSONObject, key: String, input: String): Boolean {
    if (!obj.isNull("random")) return obj.optBoolean("random")
    val name = "${key.substringAfterLast('.')} $input".lowercase()
    return name.contains("seed")
}

private data class RequestAuthSnapshot(
    val base: String,
    val cookie: String?,
    val epoch: Long,
)

class WorkbenchApi(private val settings: Settings) {

    /** 用指定会话试探 /api/me：200=有效、401=会话已失效、null=网络问题（不要因此踢账号）。 */
    /** 让自己在其它设备/页面上的登录全部失效（保留本机当前会话）。返回被撤销的会话数。 */
    suspend fun logoutAll(): Int = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/sessions/logout-all", "POST", "{}")
        json.optInt("revoked", 0)
    }

    suspend fun sessionStatus(token: String): Int? = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext 401
        val conn = try {
            newConnection("${base()}/workbench/api/me", "GET", 5000, 5000)
        } catch (e: IOException) {
            return@withContext null
        }
        try {
            conn.setRequestProperty("Cookie", "wb_session=$token")
            conn.responseCode
        } catch (e: IOException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    suspend fun sessionStatus(): Int? = sessionStatus(settings.sessionToken)

    /**
     * 只有当前已验证且 server_id 匹配固定值的线路才允许发请求。
     * 没有任何已验证线路时抛出 unverified_route，绝不退回未验证的 settings.baseUrl。
     */
    private fun base(): String {
        val target = Endpoints.activeBase(settings).trimEnd('/')
        if (target.isBlank() || !Endpoints.isVerifiedTarget(target, settings)) {
            throw ApiException("当前线路尚未通过服务器身份校验，请重新登录或检测线路", 0, "unverified_route")
        }
        return target
    }

    /** 所有连接入口：强制 HTTPS + 证书校验（系统 CA / 私网自签指纹固定）。 */
    private fun newConnection(
        url: String,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        if (!UrlPolicy.isHttps(url)) throw IOException("仅允许 HTTPS 连接")
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) {
            TlsTrust.configure(conn, settings)
        }
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        // 绝不跟随 HTTP 重定向：手写 Cookie 头不能因 30x 被带到未验证的其他主机
        conn.instanceFollowRedirects = false
        return conn
    }

    private fun open(
        path: String,
        method: String = "GET",
        body: String? = null,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 20000,
        cookieOverride: String? = null,
    ): HttpURLConnection =
        openAt(base(), path, method, body, connectTimeoutMs, readTimeoutMs, cookieOverride)

    /** 指定线路发请求（兜底重试时用）。cookieOverride 必须在写出请求体之前设置。 */
    private fun openAt(
        targetBase: String,
        path: String,
        method: String = "GET",
        body: String? = null,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 20000,
        cookieOverride: String? = null,
    ): HttpURLConnection {
        val normalizedBase = targetBase.trimEnd('/')
        if (!Endpoints.isVerifiedTarget(normalizedBase, settings)) {
            throw ApiException("目标线路尚未通过服务器身份校验，拒绝发送请求", 0, "unverified_route")
        }
        val conn = newConnection("$normalizedBase$path", method, connectTimeoutMs, readTimeoutMs)
        // 复用 TCP 连接：走 Tailscale 时每次新建连接都要多花一个 RTT
        conn.setRequestProperty("Connection", "keep-alive")
        conn.setRequestProperty("Accept", "application/json")
        (cookieOverride ?: cookieHeader())?.let { conn.setRequestProperty("Cookie", it) }
        if (path.startsWith("/workbench/api/xhh/")) {
            // 小黑盒登录态按 App 安装身份隔离：卸载/清数据后生成新身份，首次必须重新登录小黑盒。
            conn.setRequestProperty("X-Workbench-Install-Id", settings.xhhInstallId)
            conn.setRequestProperty("X-Workbench-Install-Key", settings.xhhInstallKey)
        }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        return conn
    }

    private fun readJson(
        conn: HttpURLConnection,
        requestEpoch: Long,
        consumeCookies: Boolean = true,
    ): JSONObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use {
            HttpLimits.readText(it, HttpLimits.JSON_MAX_BYTES, "服务器响应")
        }.orEmpty()
        if (code !in 200..299) {
            val errorBody = runCatching { JSONObject(text) }.getOrNull()
            val message = errorBody?.optString("error")
            val errorCode = errorBody?.optString("code").orEmpty()
            throw ApiException(message?.takeIf { it.isNotBlank() } ?: "HTTP $code", code, errorCode)
        }
        val parsed = JSONObject(text.ifBlank { "{}" })
        // 账号/服务器已切换：丢弃旧响应，且绝不能把旧响应的 Set-Cookie 写回当前设置
        if (WorkbenchStore.epoch != requestEpoch) {
            throw ApiException("账号已切换，已忽略旧请求结果", 0, "stale_epoch")
        }
        // 响应体里带 server_id 的接口必须与已固定值一致；不一致时连 Set-Cookie 都不消费。
        val returnedId = parsed.optString("server_id").trim()
        val pinned = settings.serverId.trim()
        if (returnedId.isNotBlank() && pinned.isNotBlank() && returnedId != pinned) {
            throw ApiException("服务器身份与已固定记录不一致，已拒绝响应", 409, "server_id_mismatch")
        }
        if (consumeCookies) {
            conn.headerFields.entries.firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
                ?.value
                ?.forEach { header ->
                    Regex("wb_session=([0-9a-fA-F]+)").find(header)?.let { settings.sessionToken = it.groupValues[1] }
                }
        }
        return parsed
    }

    /**
     * 统一请求入口：当前线路网络出错时只对其它已验证线路重试（仅 GET，避免 POST 重复执行）。
     * 不在失败时静默切公网兜底：交给 resolve / 后台 15s 轮询重新选路，避免打破手动路线模式。
     */
    private suspend fun call(
        path: String,
        method: String = "GET",
        body: String? = null,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 20000,
        cookieOverride: String? = null,
        consumeCookies: Boolean = true,
    ): JSONObject {
        val epoch = WorkbenchStore.epoch
        fun ensureEpoch() {
            if (epoch != WorkbenchStore.epoch) {
                throw ApiException("账号已切换，已忽略旧请求结果", 0, "stale_epoch")
            }
        }
        // 等线路选完再发第一次请求，避免先打到慢线路上（最多等 1.5s）
        Endpoints.awaitReady()
        return try {
            val result = readJson(
                open(path, method, body, connectTimeoutMs, readTimeoutMs, cookieOverride),
                epoch,
                consumeCookies,
            )
            ensureEpoch()
            result
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            // 只对 GET 重试（POST 不能重复执行）：主地址 → 备用公网地址
            if (method != "GET") throw e
            var retryApiError: ApiException? = null
            for (target in Endpoints.retryBases(settings)) {
                try {
                    val result = readJson(
                        openAt(target, path, method, body, connectTimeoutMs, readTimeoutMs, cookieOverride),
                        epoch,
                        consumeCookies,
                    )
                    ensureEpoch()
                    return result
                } catch (e2: ApiException) {
                    if (e2.errorCode == "stale_epoch") throw e2
                    // 重试线路收到 HTTP 错误（尤其 401）：优先把真实 HTTP 结果交回调用方，
                    // 不能被原始网络异常吞掉导致会话失效被误判成断网。
                    retryApiError = e2
                } catch (e2: IOException) {
                    // 这条也不通，试下一条
                }
            }
            if (retryApiError != null) throw retryApiError!!
            throw e
        }
    }

    /** 账号密码登录：成功后服务端会下发 wb_session，readJson 会自动存进 Settings。 */
    suspend fun login(
        username: String,
        password: String,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 20000,
    ): LoginResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("username", username).put("password", password).toString()
        val json = call(
            "/workbench/api/login",
            "POST",
            body,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
        val serverId = json.optString("server_id").trim()
        if (serverId.isNotBlank()) {
            val pinned = settings.serverId.trim()
            if (pinned.isNotBlank() && pinned != serverId) {
                throw ApiException("服务器身份与已固定记录不一致，已停止登录", 409, "server_id_mismatch")
            }
            if (pinned.isBlank()) settings.serverId = serverId
        }
        LoginResult(
            account = json.optJSONObject("account"),
            passwordChangeRequired = json.optBoolean("password_change_required", false),
        )
    }

    /**
     * 退出登录：让服务端把这个会话删掉（这样它不会在服务端挂 30 天）。
     * session 显式传入并在请求体发送前写入 Cookie 头，不能依赖可能已被清空的 settings。
     */
    suspend fun logout(
        session: String = settings.sessionToken,
        targetBase: String? = null,
    ) = withContext(Dispatchers.IO) {
        if (session.isBlank()) return@withContext
        val epoch = WorkbenchStore.epoch
        val target = targetBase?.trim()?.trimEnd('/').orEmpty()
        if (target.isBlank() || !Endpoints.isVerifiedTarget(target, settings)) return@withContext
        runCatching {
            val conn = openAt(
                target,
                "/workbench/api/logout",
                "POST",
                "{}",
                cookieOverride = "wb_session=$session",
            )
            // 退出登录的响应绝不写回 Set-Cookie（调用方可能已清空本地凭据）
            readJson(conn, epoch, consumeCookies = false)
        }
        Unit
    }

    suspend fun templates(): Pair<List<TemplateInfo>, Boolean> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/templates")
        val list = json.optJSONArray("templates") ?: JSONArray()
        val items = (0 until list.length()).map { i ->
            val item = list.getJSONObject(i)
            TemplateInfo(
                id = item.optString("id"),
                name = item.optString("name"),
                paramCount = item.optInt("param_count"),
                updatedAt = item.optDouble("updated_at", 0.0),
                hasImage = item.optBoolean("has_image", false),
                hasText = item.optBoolean("has_text", false),
            )
        }
        items to json.optBoolean("admin")
    }

    suspend fun template(id: String): TemplateDetail = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/templates/${enc(id)}").getJSONObject("template")
        val params = json.optJSONObject("manifest")?.optJSONArray("params") ?: JSONArray()
        val specs = (0 until params.length()).map { i ->
            val p = params.getJSONObject(i)
            val options = p.optJSONArray("options")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList()
            val optionNotes = parseOptionNotes(p.optJSONObject("option_notes"))
            ParamSpec(
                key = p.optString("key"),
                label = p.optString("label").ifBlank { p.optString("key") },
                type = p.optString("type", "text"),
                default = p.opt("default").takeUnless { it == JSONObject.NULL },
                min = p.optDouble("min", Double.NaN).takeUnless { it.isNaN() },
                max = p.optDouble("max", Double.NaN).takeUnless { it.isNaN() },
                step = p.optDouble("step", Double.NaN).takeUnless { it.isNaN() },
                options = options,
                multiline = p.optBoolean("multiline"),
                integer = p.optBoolean("integer"),
                random = inferParamRandom(p, p.optString("key"), p.optString("input")),
                optionNotes = optionNotes,
            )
        }
        TemplateDetail(
            id = json.optString("id"),
            name = json.optString("name"),
            params = specs,
            source = json.optString("source").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun generate(
        templateId: String,
        params: Map<String, Any?>,
        batch: Int,
        varySeed: Boolean = false,
        randomSeeds: Set<String>? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("template_id", templateId)
                put("batch", batch)
                // 「按这条再来一张」用它强制换种子，否则 ComfyUI 会直接命中缓存返回同一张
                put("vary_seed", varySeed)
                // 显式指定本次要随机的 key：其余 random 参数即使等于 default 也按传入值保留
                if (randomSeeds != null) put("random_seeds", JSONArray(randomSeeds.toList()))
                put("params", JSONObject(params.mapValues { it.value ?: "" }))
            }
            call("/workbench/api/generate", "POST", body.toString()).optString("run_id")
        }

    suspend fun run(id: String): RunInfo = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/runs/${enc(id)}").getJSONObject("run")
        val items = json.optJSONArray("items") ?: JSONArray()
        val parsed = (0 until items.length()).map { i ->
            val item = items.getJSONObject(i)
            val images = item.optJSONArray("images")?.let { arr -> (0 until arr.length()).map { k -> parseImage(arr.getJSONObject(k)) } } ?: emptyList()
            RunItem(
                index = item.optInt("index", i),
                status = item.text("status"),
                error = item.text("error").takeIf { it.isNotBlank() },
                images = images,
            )
        }
        val params: Map<String, Any?> = json.optJSONObject("params")?.let { obj ->
            buildMap<String, Any?> {
                obj.keys().forEach { key ->
                    val value = obj.opt(key)
                    put(key, if (value == JSONObject.NULL) null else value)
                }
            }
        } ?: emptyMap()
        RunInfo(
            id = json.optString("id"),
            templateId = json.optString("template_id"),
            templateName = json.text("template_name"),
            status = json.text("status"),
            items = parsed,
            params = params,
            progress = json.optInt("progress", -1),
            createdAt = json.optDouble("created_at", 0.0),
        )
    }

    /** 取消生成：返回 true=确实取消了；false=服务端说任务已经结束。 */
    suspend fun cancel(id: String): Boolean = withContext(Dispatchers.IO) {
        call("/workbench/api/runs/${enc(id)}/cancel", "POST", "{}").optBoolean("cancelled", true)
    }

    suspend fun gallery(limit: Int = 60): List<GalleryRun> = galleryPage(limit).runs

    suspend fun galleryPage(
        limit: Int = 60,
        before: Double? = null,
        beforeId: String = "",
    ): GalleryPage = withContext(Dispatchers.IO) {
        val query = StringBuilder("/workbench/api/gallery?limit=$limit")
        if (before != null && before > 0) query.append("&before=").append(before)
        if (beforeId.isNotBlank()) query.append("&before_id=").append(enc(beforeId))
        val json = call(query.toString())
        val runs = json.optJSONArray("runs") ?: JSONArray()
        val nextBefore = if (json.has("next_before") && !json.isNull("next_before")) {
            json.optDouble("next_before", 0.0).takeIf { it > 0.0 }
        } else null
        val nextBeforeId = json.optString("next_before_id").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val parsed = (0 until runs.length()).map { i ->
            val run = runs.getJSONObject(i)
            val images = run.optJSONArray("images")?.let { arr -> (0 until arr.length()).map { k -> parseImage(arr.getJSONObject(k)) } } ?: emptyList()
            val paramsJson = run.optJSONObject("params")
            GalleryRun(
                id = run.optString("id"),
                templateId = run.text("template_id"),
                templateName = run.optString("template_name"),
                createdAt = run.optDouble("created_at", 0.0),
                images = images,
                prompt = run.text("prompt"),
                negative = run.text("negative"),
                params = paramsJson?.let { obj ->
                    buildMap { obj.keys().forEach { key -> put(key, obj.opt(key)) } }
                } ?: emptyMap(),
            )
        }
        GalleryPage(parsed, nextBefore, nextBeforeId)
    }

    suspend fun runs(
        limit: Int = 30,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 20000,
    ): List<QueueRun> = withContext(Dispatchers.IO) {
        val json = call(
            "/workbench/api/runs?limit=$limit",
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
        val list = json.optJSONArray("runs") ?: JSONArray()
        (0 until list.length()).map { i ->
            val run = list.getJSONObject(i)
            QueueRun(
                id = run.optString("id"),
                templateId = run.optString("template_id"),
                templateName = run.optString("template_name"),
                status = run.optString("status"),
                createdAt = run.optDouble("created_at", 0.0),
                duration = run.optDouble("duration", -1.0).takeIf { it >= 0 },
                imageCount = run.optInt("image_count", 0),
                batch = run.optInt("batch", 0),
                error = run.optString("error").takeIf { it.isNotBlank() && it != "null" },
                addr = run.optString("addr").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                remaining = run.optInt("remaining", -1),
                executing = run.optBoolean("executing", true),
                progress = run.optInt("progress", -1),
                phase = run.optString("phase"),
            )
        }
    }

    /** 提示词库：kind 传 positive / negative；null 或 all 表示不按正反向过滤。 */
    suspend fun prompts(kind: String? = null): List<PromptItem> = withContext(Dispatchers.IO) {
        val filter = kind?.trim().orEmpty()
        val query = if (filter.isBlank() || filter == "all") "" else "?kind=${enc(filter)}"
        val json = call("/workbench/api/prompts$query")
        val list = json.optJSONArray("prompts") ?: JSONArray()
        (0 until list.length()).map { i -> parsePrompt(list.getJSONObject(i)) }
    }

    /**
     * 新建一条提示词。
     *
     * shared 传 null 表示不提交这个字段（普通账号没有共享权限，交给服务端按默认 false 处理）。
     * 服务端新版本会回写完整条目；老版本只回 id 时按提交内容合成一条，界面不用等下一次刷新。
     */
    suspend fun createPrompt(
        text: String,
        label: String,
        kind: String = "positive",
        template: String? = null,
        shared: Boolean? = null,
        categories: List<ExpandCategory> = emptyList(),
    ): PromptSaveResult = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("text", text)
            put("label", label)
            put("kind", kind)
            if (!template.isNullOrBlank()) put("template", template)
            if (shared != null) put("shared", shared)
            if (categories.isNotEmpty()) {
                put("categories", JSONArray().apply {
                    categories.forEach { item ->
                        if (item.key.isNotBlank() && item.text.isNotBlank()) {
                            put(JSONObject().put("key", item.key).put("text", item.text.trim()))
                        }
                    }
                })
            }
        }
        val json = call("/workbench/api/prompts", "POST", body.toString())
        val prompt = json.optJSONObject("prompt")?.let { parsePrompt(it) }
            ?: json.optString("id").takeIf { it.isNotBlank() }?.let {
                PromptItem(
                    id = it,
                    text = text,
                    label = label,
                    template = template.orEmpty(),
                    kind = kind,
                    shared = shared == true,
                )
            }
        PromptSaveResult(
            prompt = prompt,
            saved = json.optInt("saved", 1),
            skipped = json.optInt("skipped", 0),
            duplicate = json.optBoolean("duplicate", false),
        )
    }

    suspend fun dedupePrompts(): Int = withContext(Dispatchers.IO) {
        call("/workbench/api/prompts/dedupe", "POST", "{}").optInt("removed", 0)
    }

    /** 提示词库批量操作：share / unshare / disable / enable / delete。 */
    suspend fun bulkPrompts(action: String, ids: List<String>): Int = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("action", action)
            put("ids", JSONArray(ids))
        }
        call("/workbench/api/prompts/bulk", "POST", body.toString(), readTimeoutMs = 60000)
            .optInt("updated", 0)
    }

    /** 让本机 Ollama 根据提示词内容生成简洁中文标题；失败由调用方使用原命名策略兜底。 */
    suspend fun generatePromptTitle(text: String, kind: String = "positive"): String = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("text", text.take(4000))
            .put("kind", kind)
            .toString()
        call(
            "/workbench/api/title",
            "POST",
            body,
            connectTimeoutMs = 8000,
            readTimeoutMs = 90000,
        ).optString("title").trim()
    }

    /** 改一条提示词：只提交传进来的字段（null = 不改）。 */
    suspend fun updatePrompt(
        id: String,
        text: String? = null,
        label: String? = null,
        kind: String? = null,
        shared: Boolean? = null,
        category: String? = null,
        disabled: Boolean? = null,
    ): PromptItem? = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (text != null) put("text", text)
            if (label != null) put("label", label)
            if (kind != null) put("kind", kind)
            if (shared != null) put("shared", shared)
            if (category != null) put("category", category)
            if (disabled != null) put("disabled", disabled)
        }
        val json = call("/workbench/api/prompts/${enc(id)}", "PATCH", body.toString())
        json.optJSONObject("prompt")?.let { parsePrompt(it) }
    }

    suspend fun deletePrompt(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/prompts/${enc(id)}", "DELETE")
        Unit
    }

    /** 当前账号可见的主题搭配包 + 词库可用主题（传 template 时返回匹配工作流 + 通用的包）。 */
    suspend fun promptPacks(template: String? = null): PromptPackCatalog = withContext(Dispatchers.IO) {
        val query = if (template.isNullOrBlank()) "" else "?template=${enc(template)}"
        val json = call("/workbench/api/prompt-packs$query")
        val list = json.optJSONArray("packs") ?: JSONArray()
        val packs = (0 until list.length()).map { i -> parsePromptPack(list.getJSONObject(i)) }
        val themeArr = json.optJSONArray("library_themes") ?: JSONArray()
        val themes = (0 until themeArr.length()).mapNotNull { i ->
            val o = themeArr.optJSONObject(i) ?: return@mapNotNull null
            val label = o.text("label")
            if (label.isBlank()) return@mapNotNull null
            val cats = o.optJSONArray("categories")?.let { arr ->
                (0 until arr.length()).mapNotNull { k -> arr.optString(k).takeIf { it.isNotBlank() } }
            } ?: emptyList()
            PromptThemeOption(label = label, count = o.optInt("count", 0), categories = cats)
        }
        PromptPackCatalog(packs = packs, themes = themes)
    }

    suspend fun createPromptPack(
        name: String,
        positiveText: String? = null,
        slots: Map<String, List<String>>? = null,
        supplements: List<String>? = null,
        description: String = "",
        template: String? = null,
        shared: Boolean? = null,
    ): PromptPack = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("name", name)
            if (description.isNotBlank()) put("description", description)
            if (!template.isNullOrBlank()) put("template", template)
            if (shared != null) put("shared", shared)
            if (slots != null) {
                put("slots", packSlotsJson(slots))
                if (supplements != null) put("supplements", JSONArray(supplements))
            } else if (!positiveText.isNullOrBlank()) {
                put("positive_text", positiveText)
            }
        }
        val json = call("/workbench/api/prompt-packs", "POST", body.toString(), readTimeoutMs = 30000)
        parsePromptPack(json.getJSONObject("pack"))
    }

    suspend fun updatePromptPack(
        id: String,
        name: String? = null,
        description: String? = null,
        template: String? = null,
        shared: Boolean? = null,
        slots: Map<String, List<String>>? = null,
        supplements: List<String>? = null,
        positiveText: String? = null,
    ): PromptPack = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (name != null) put("name", name)
            if (description != null) put("description", description)
            if (template != null) put("template", template)
            if (shared != null) put("shared", shared)
            if (slots != null) put("slots", packSlotsJson(slots))
            if (supplements != null) put("supplements", JSONArray(supplements))
            if (positiveText != null) put("positive_text", positiveText)
        }
        val json = call("/workbench/api/prompt-packs/${enc(id)}", "PATCH", body.toString(), readTimeoutMs = 30000)
        parsePromptPack(json.getJSONObject("pack"))
    }

    suspend fun deletePromptPack(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/prompt-packs/${enc(id)}", "DELETE")
        Unit
    }

    /** 主题抽卡：传 packId 抽指定搭配包，传 theme 从词库该主题随机抽，都不传时随机选可用搭配/词库主题。 */
    suspend fun drawPromptPack(
        templateName: String? = null,
        templateId: String? = null,
        packId: String? = null,
        theme: String? = null,
        exclude: List<String> = emptyList(),
    ): PromptDrawResult = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (!packId.isNullOrBlank()) put("pack_id", packId)
            if (!theme.isNullOrBlank()) put("theme", theme)
            if (!templateName.isNullOrBlank()) put("template", templateName)
            if (!templateId.isNullOrBlank()) put("template_id", templateId)
            if (exclude.isNotEmpty()) put("exclude", JSONArray(exclude))
        }
        val json = call("/workbench/api/prompt-packs/draw", "POST", body.toString(), readTimeoutMs = 30000)
        val items = json.optJSONArray("items")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val text = o.text("text")
                if (text.isBlank()) null else PromptDrawnItem(
                    category = o.text("category"),
                    label = o.text("label"),
                    text = text,
                    id = o.text("id"),
                )
            }
        } ?: emptyList()
        val supplements = json.optJSONArray("supplements")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        } ?: emptyList()
        PromptDrawResult(
            pack = json.optJSONObject("pack")?.let { parsePromptPack(it) },
            items = items,
            supplements = supplements,
            positive = json.text("positive"),
            theme = json.text("theme"),
        )
    }

    private fun packSlotsJson(slots: Map<String, List<String>>): JSONObject = JSONObject().apply {
        slots.forEach { (category, texts) ->
            val arr = JSONArray()
            texts.forEach { text ->
                if (text.isNotBlank()) arr.put(JSONObject().put("text", text.trim()))
            }
            if (arr.length() > 0) put(category, arr)
        }
    }

    private fun parsePromptPack(item: JSONObject): PromptPack {
        val slots = item.optJSONArray("slots")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val category = o.text("category")
                if (category.isBlank()) return@mapNotNull null
                val items = o.optJSONArray("items")?.let { list ->
                    (0 until list.length()).mapNotNull { j ->
                        val io = list.optJSONObject(j) ?: return@mapNotNull null
                        val text = io.text("text")
                        if (text.isBlank()) null else PromptPackItem(id = io.text("id"), text = text)
                    }
                } ?: emptyList()
                PromptPackSlot(
                    category = category,
                    label = o.text("label").ifBlank { PromptCategories.label(category) },
                    items = items,
                )
            }.filter { it.items.isNotEmpty() }
        } ?: emptyList()
        val supplements = item.optJSONArray("supplements")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        } ?: emptyList()
        return PromptPack(
            id = item.text("id"),
            name = item.text("name"),
            description = item.text("description"),
            template = item.text("template"),
            owner = item.text("owner"),
            shared = item.optBoolean("shared", false),
            slots = slots,
            supplements = supplements,
            canManage = if (item.has("can_manage")) item.optBoolean("can_manage", false) else null,
            createdAt = item.optDouble("created_at", 0.0),
            updatedAt = item.optDouble("updated_at", 0.0),
        )
    }

    /* ───────────── 小黑盒帖子提示词导入 ───────────── */

    suspend fun xhhStatus(): Boolean = withContext(Dispatchers.IO) {
        call("/workbench/api/xhh/status").optBoolean("logged_in")
    }

    suspend fun xhhExtract(input: String): XhhExtractResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("input", input).toString()
        val json = call("/workbench/api/xhh/extract", "POST", body, readTimeoutMs = 60000)
        val post = json.optJSONObject("post")
        XhhExtractResult(
            post = XhhPost(
                id = post?.optString("id").orEmpty(),
                title = post?.optString("title").orEmpty(),
                author = post?.optString("author").orEmpty(),
                avatar = post?.optString("avatar").orEmpty(),
                createdAt = post?.optLong("created_at", 0L) ?: 0L,
                url = post?.optString("url").orEmpty(),
                imageCount = post?.optInt("image_count", 0) ?: 0,
            ),
            positive = json.optString("positive"),
            negative = json.optString("negative"),
            method = json.optString("method"),
        )
    }

    suspend fun xhhFeed(cursor: String? = null, limit: Int = 12): XhhFeedPage = withContext(Dispatchers.IO) {
        val query = buildString {
            append("/workbench/api/xhh/feed?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(enc(cursor))
        }
        val json = call(query, readTimeoutMs = 45000)
        val list = json.optJSONArray("posts") ?: JSONArray()
        val posts = (0 until list.length()).map { index ->
            val post = list.getJSONObject(index)
            val topics = post.optJSONArray("topics")
            XhhPost(
                id = post.optString("id"),
                title = post.optString("title"),
                author = post.optString("author"),
                avatar = post.optString("avatar"),
                createdAt = post.optLong("created_at", 0L),
                url = post.optString("url"),
                imageCount = post.optInt("image_count", 0),
                description = post.optString("description"),
                topics = topics?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optString(i).takeIf { it.isNotBlank() }
                    }
                } ?: emptyList(),
            )
        }
        XhhFeedPage(
            posts = posts,
            cursor = json.optString("cursor"),
            hasMore = json.optBoolean("has_more", true),
        )
    }

    suspend fun xhhQrStart(force: Boolean = false): XhhQrStart = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { if (force) put("force", true) }.toString()
        val json = call("/workbench/api/xhh/login/qr", "POST", body, readTimeoutMs = 40000)
        XhhQrStart(
            loggedIn = json.optBoolean("logged_in"),
            image = json.optString("image"),
            qrId = json.optString("qr_id"),
            expiresIn = json.optInt("expires_in", 120),
        )
    }

    suspend fun xhhQrPoll(qrId: String): XhhQrPoll = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/xhh/login/qr/${enc(qrId)}")
        XhhQrPoll(status = json.optString("status"), error = json.optString("error"))
    }

    suspend fun xhhSendCode(phone: String, force: Boolean = false): Int = withContext(Dispatchers.IO) {
        val body = JSONObject().put("phone", phone).apply { if (force) put("force", true) }.toString()
        call("/workbench/api/xhh/login/send_code", "POST", body, readTimeoutMs = 40000)
            .optInt("remain_seconds", 60)
    }

    suspend fun xhhLoginCode(phone: String, code: String, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("phone", phone).put("code", code)
                .apply { if (force) put("force", true) }
                .toString()
            call("/workbench/api/xhh/login/code", "POST", body, readTimeoutMs = 40000)
                .optBoolean("logged_in")
        }

    private fun parsePrompt(item: JSONObject): PromptItem {
        val created = item.optDouble("created_at", 0.0)
        val updated = item.optDouble("updated_at", 0.0)
        val themes = item.optJSONArray("themes")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        } ?: emptyList()
        return PromptItem(
            id = item.optString("id"),
            text = item.text("text"),
            label = item.text("label"),
            template = item.text("template"),
            kind = item.text("kind").ifBlank { "positive" },
            shared = item.optBoolean("shared"),
            disabled = item.optBoolean("disabled", false),
            createdAt = created,
            // 老数据没有 updated_at：退回 created_at，界面不要显示 1970
            updatedAt = updated.takeIf { it > 0.0 } ?: created,
            category = item.optString("category").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            categoryLabel = item.optString("category_label").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            categoryLocked = item.optBoolean("category_locked", false),
            parentId = item.optString("parent_id").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            canManage = if (item.has("can_manage")) item.optBoolean("can_manage", false) else null,
            themes = themes,
            themed = item.optBoolean("themed", themes.isNotEmpty()),
        )
    }

    private fun parseMe(json: JSONObject): Me {
        val limit = json.optJSONObject("limit")
        val account = json.optJSONObject("account")
        return Me(
            admin = json.optBoolean("admin"),
            remaining = limit?.optInt("remaining", -1)?.takeIf { it >= 0 },
            expired = limit?.optBoolean("expired") ?: false,
            accountRole = account?.optString("role")?.takeIf { it.isNotBlank() },
            accountUsername = account?.optString("username")?.takeIf { it.isNotBlank() },
            passwordChangeRequired = json.optBoolean("password_change_required", false),
        )
    }

    suspend fun me(): Me = withContext(Dispatchers.IO) {
        parseMe(call("/workbench/api/me"))
    }

    /** 用待切换账号的会话令牌先校验身份，不改动当前 Settings/Session。 */
    suspend fun meWithToken(token: String): Me = withContext(Dispatchers.IO) {
        if (token.isBlank()) throw ApiException("会话为空", 401, "need_login")
        val json = call(
            "/workbench/api/me",
            cookieOverride = "wb_session=$token",
            consumeCookies = false,
        )
        parseMe(json)
    }

    /** 修改自己的密码：首次强制改密时无需旧密码，当前会话即可。 */
    suspend fun changeOwnPassword(password: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("password", password).toString()
        call("/workbench/api/me/password", "POST", body)
        Unit
    }

    suspend fun status(): JSONObject = withContext(Dispatchers.IO) {
        call("/workbench/api/status")
    }

    suspend fun accounts(): List<AccountInfo> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/accounts")
        val arr = json.optJSONArray("accounts") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val tpl = o.optJSONArray("templates")?.let { a -> (0 until a.length()).map { a.getString(it) } }
            AccountInfo(
                id = o.optString("id"),
                username = o.optString("username"),
                role = o.optString("role", "user"),
                templates = tpl,
                disabled = o.optBoolean("disabled"),
                lastLogin = if (o.isNull("last_login")) null else o.optDouble("last_login"),
                sessions = o.optInt("sessions", 0),
            )
        }
    }

    suspend fun createAccount(username: String, password: String, role: String): AccountInfo =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("username", username)
                .put("password", password)
                .put("role", role)
                .put("templates", JSONArray())
                .toString()
            val json = call("/workbench/api/accounts", "POST", body)
            val o = json.getJSONObject("account")
            AccountInfo(
                id = o.optString("id"),
                username = o.optString("username"),
                role = o.optString("role", "user"),
                templates = emptyList(),
                disabled = o.optBoolean("disabled"),
                lastLogin = null,
                sessions = 0,
            )
        }

    suspend fun updateAccount(
        id: String,
        password: String? = null,
        role: String? = null,
        templates: List<String>? = null,
        allTemplates: Boolean = false,
        disabled: Boolean? = null,
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject()
        password?.let { body.put("password", it) }
        role?.let { body.put("role", it) }
        disabled?.let { body.put("disabled", it) }
        if (templates != null || allTemplates) {
            body.put("templates", if (allTemplates) JSONObject.NULL else JSONArray(templates ?: emptyList<String>()))
        }
        call("/workbench/api/accounts/${enc(id)}", "PATCH", body.toString())
        Unit
    }

    suspend fun deleteAccount(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/accounts/${enc(id)}", "DELETE")
        Unit
    }

    /** 管理员把某个账号的所有会话踢下线；返回撤销的会话数。 */
    suspend fun logoutAccount(id: String): Int = withContext(Dispatchers.IO) {
        call("/workbench/api/accounts/${enc(id)}/logout", "POST", "{}").optInt("revoked", 0)
    }

    /** 管理员让除当前会话外的所有会话失效（清理历史遗留会话）。 */
    suspend fun adminLogoutAll(): Int = withContext(Dispatchers.IO) {
        call("/workbench/api/accounts/logout-all", "POST", "{}").optInt("revoked", 0)
    }

    suspend fun remote(): RemoteInfo = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/remote")
        val remote = json.optJSONObject("remote") ?: JSONObject()
        RemoteInfo(
            status = remote.optString("status"),
            url = remote.optString("url"),
            provider = remote.optString("provider"),
            error = remote.optString("error"),
            enableUrl = remote.optString("enable_url"),
        )
    }

    suspend fun remoteStart(provider: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/remote/start", "POST", JSONObject().put("provider", provider).toString())
        Unit
    }

    suspend fun remoteStop() = withContext(Dispatchers.IO) {
        call("/workbench/api/remote/stop", "POST", "{}")
        Unit
    }

    suspend fun renameTemplate(id: String, name: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/templates/${enc(id)}", "PATCH", JSONObject().put("name", name).toString())
        Unit
    }

    suspend fun deleteTemplate(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/templates/${enc(id)}", "DELETE")
        Unit
    }

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        runCatching { call("/workbench/api/health") }.isSuccess
    }

    suspend fun favorites(): Set<String> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/favorites")
        val arr = json.optJSONArray("favorites") ?: JSONArray()
        (0 until arr.length()).map { arr.getString(it) }.toSet()
    }

    /** 批量删除图片（只能删自己出的图；input 参考图后端会拒绝）。返回实际删除张数。 */
    suspend fun deleteImages(items: List<ImageRef>): Int = withContext(Dispatchers.IO) {
        val arr = JSONArray()
        items.forEach { image ->
            arr.put(JSONObject().apply {
                put("filename", image.filename)
                put("subfolder", image.subfolder)
                put("type", image.type)
            })
        }
        val body = JSONObject().put("items", arr).toString()
        call("/workbench/api/images/delete", "POST", body).optInt("removed")
    }

    suspend fun bulkFavorite(images: List<ImageRef>, on: Boolean): Int = withContext(Dispatchers.IO) {
        if (images.isEmpty()) return@withContext 0
        val body = JSONObject().apply {
            put("on", on)
            put("items", JSONArray().apply {
                images.forEach { image ->
                    put(JSONObject().apply {
                        put("filename", image.filename)
                        put("subfolder", image.subfolder)
                        put("type", image.type)
                        if (image.mtime > 0) put("v", image.mtime)
                    })
                }
            })
        }
        call("/workbench/api/favorites/bulk", "POST", body.toString()).optInt("updated", 0)
    }

    suspend fun toggleFavorite(image: ImageRef, on: Boolean): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("filename", image.filename)
            put("subfolder", image.subfolder)
            put("type", image.type)
            put("on", on)
        }
        call("/workbench/api/favorites", "POST", body.toString()).optBoolean("on")
    }

    /** WD14 图片反推：filename 为 uploadImage 返回的 input 文件名。首次加载 ONNX 可能较慢。 */
    suspend fun reverseTag(filename: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("filename", filename).toString()
        call(
            "/workbench/api/tagger",
            "POST",
            body,
            connectTimeoutMs = 8000,
            readTimeoutMs = 180000,
        ).optString("tags")
    }

    /** 把英文反推标签交给本机 Ollama 按九大分类扩写成中文提示词。 */
    suspend fun expandPrompt(tags: String): ExpandResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("tags", tags).toString()
        val json = call(
            "/workbench/api/expand",
            "POST",
            body,
            connectTimeoutMs = 8000,
            readTimeoutMs = 240000,
        )
        val prompt = json.optString("prompt").trim()
        val array = json.optJSONArray("categories") ?: JSONArray()
        val categories = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val key = item.optString("key").trim()
            val text = item.optString("text").trim()
            if (key.isBlank() || text.isBlank()) {
                null
            } else {
                val label = item.optString("label").trim().ifBlank { PromptCategories.label(key) }
                ExpandCategory(key = key, label = label, text = text)
            }
        }
        ExpandResult(prompt = prompt, categories = categories)
    }

    suspend fun uploadImage(bytes: ByteArray, filename: String, mime: String): String = withContext(Dispatchers.IO) {
        if (bytes.size > HttpLimits.UPLOAD_MAX_BYTES) {
            throw ApiException("图片太大（上限 32 MB）")
        }
        val random = ByteArray(18).also { SecureRandom().nextBytes(it) }
        var boundary = "----wb" + random.joinToString("") { "%02x".format(it) }
        while (containsBytes(bytes, boundary.toByteArray(StandardCharsets.UTF_8))) {
            SecureRandom().nextBytes(random)
            boundary = "----wb" + random.joinToString("") { "%02x".format(it) }
        }
        val safeFilename = filename
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\r\\n\"\\\\]"), "_")
            .ifBlank { "image.png" }
        // MIME 可能来自不可信 ContentProvider：只允许简单 image/* token，否则退回 image/jpeg
        val safeMime = mime.trim().lowercase().takeIf {
            Regex("^image/[a-z0-9.+-]{1,64}$").matches(it)
        } ?: "image/jpeg"
        val auth = captureAuth()
        val conn = newConnection("${auth.base}/workbench/api/upload", "POST", 8000, 60000)
        conn.doOutput = true
        auth.cookie?.let { conn.setRequestProperty("Cookie", it) }
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        val output = conn.outputStream
        output.write(("--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"image\"; filename=\"$safeFilename\"\r\n" +
            "Content-Type: $safeMime\r\n\r\n").toByteArray(StandardCharsets.UTF_8))
        output.write(bytes)
        output.write("\r\n--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
        output.write("Content-Disposition: form-data; name=\"type\"\r\n\r\ninput\r\n".toByteArray(StandardCharsets.UTF_8))
        output.write("--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
        output.close()
        val json = readJson(conn, auth.epoch)
        json.optString("name").ifBlank { throw ApiException("上传失败：服务器没有返回文件名") }
    }

    suspend fun download(image: ImageRef): ByteArray = withContext(Dispatchers.IO) {
        val auth = captureAuth()
        val conn = newConnection("${auth.base}${downloadPath(image)}", "GET", 8000, 60000)
        auth.cookie?.let { conn.setRequestProperty("Cookie", it) }
        if (conn.responseCode !in 200..299) throw ApiException("下载失败（HTTP ${conn.responseCode}）")
        val bytes = conn.inputStream.use {
            HttpLimits.readLimited(it, HttpLimits.IMAGE_MAX_BYTES, "图片")
        }
        if (WorkbenchStore.epoch != auth.epoch) {
            throw ApiException("账号已切换，已忽略旧请求结果", 0, "stale_epoch")
        }
        bytes
    }

    /** 加载图片时也要带的身份头：图片接口和 JSON 接口一样要鉴权。 */
    /** 账户会话 Cookie；所有鉴权只认账号会话。 */
    private fun cookieHeader(): String? =
        if (settings.sessionToken.isNotBlank()) "wb_session=${settings.sessionToken}" else null

    /** 同一请求的目标线路、凭据和世代号必须来自同一个快照，避免切服/切号途中串用。 */
    private fun captureAuth(): RequestAuthSnapshot {
        val epoch = WorkbenchStore.epoch
        val target = base()
        val cookie = cookieHeader()
        if (WorkbenchStore.epoch != epoch) {
            throw ApiException("账号已切换，已忽略旧请求结果", 0, "stale_epoch")
        }
        if (!Endpoints.isVerifiedTarget(target, settings)) {
            throw ApiException("目标线路尚未通过服务器身份校验，拒绝发送请求", 0, "unverified_route")
        }
        return RequestAuthSnapshot(target, cookie, epoch)
    }

    fun authHeaders(): Map<String, String> = buildMap {
        // 只有调用方即将访问的线路已经通过 server_id 验证时才附带凭据
        val target = Endpoints.activeBase(settings)
        if (target.isNotBlank() && Endpoints.isVerifiedTarget(target, settings)) {
            cookieHeader()?.let { put("Cookie", it) }
        }
    }

    /**
     * 当前线路 + 身份指纹：给 Coil 的 ImageRequest 当缓存 key。
     * 切局域网/Tailscale 或换服务器、换令牌以后，同一张缩略图必须按新地址重新请求。
     */
    fun requestIdentity(): String {
        val target = Endpoints.activeBase(settings)
        return "$target|${settings.serverId}|${settings.sessionToken.hashCode()}"
    }

    fun imageUrl(image: ImageRef, width: Int? = null): String {
        val target = Endpoints.activeBase(settings)
        if (target.isBlank() || !Endpoints.isVerifiedTarget(target, settings)) return ""
        val query = buildString {
            append("filename=").append(enc(image.filename))
            append("&subfolder=").append(enc(image.subfolder))
            append("&type=").append(enc(image.type.ifBlank { "output" }))
            if (width != null) append("&w=").append(width)
            // 与网页端一致的版本号：同名文件被重写后不会继续吃 Coil 的旧缓存
            if (image.mtime > 0) append("&v=").append(image.mtime)
        }
        return "$target/workbench/api/image?$query"
    }

    private fun downloadPath(image: ImageRef): String {
        val query = buildString {
            append("filename=").append(enc(image.filename))
            append("&subfolder=").append(enc(image.subfolder))
            append("&type=").append(enc(image.type.ifBlank { "output" }))
        }
        return "/workbench/api/download?$query"
    }

    fun downloadUrl(image: ImageRef): String = "${base()}${downloadPath(image)}"

    private fun parseImage(obj: JSONObject) = ImageRef(
        filename = obj.optString("filename"),
        subfolder = obj.optString("subfolder"),
        type = obj.optString("type", "output"),
        mtime = obj.optLong("mtime", 0L),
    )

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    /** 检查上传字节中是否包含随机 multipart boundary，确保客户端无法伪造分段。 */
    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        if (needle.size > haystack.size) return false
        val first = needle[0]
        val limit = haystack.size - needle.size
        var i = 0
        while (i <= limit) {
            if (haystack[i] == first) {
                var j = 1
                while (j < needle.size && haystack[i + j] == needle[j]) j++
                if (j == needle.size) return true
            }
            i++
        }
        return false
    }

    /** JSONObject.optString 对 JSON null 会返回字面量 "null"，这里统一当成空串。 */
    private fun JSONObject.text(key: String): String =
        optString(key).takeIf { it.isNotBlank() && it != "null" }.orEmpty()
}
