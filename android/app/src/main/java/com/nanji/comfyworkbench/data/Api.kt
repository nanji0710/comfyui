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
)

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
    val templateName: String,
    val status: String,
    val items: List<RunItem>,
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
    val templateName: String,
    val status: String,
    val createdAt: Double,
    val duration: Double?,
    val imageCount: Int,
    val error: String?,
    val addr: String = "",
    val token: String = "",
)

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
    val createdAt: Double = 0.0,
    val updatedAt: Double = 0.0,
) {
    val title: String
        get() = label.ifBlank { text.replace("\n", " ").take(14) }

    /** 反向提示词：列表分组 / 筛选都按它判断。 */
    val isNegative: Boolean
        get() = kind.equals("negative", ignoreCase = true)
}

data class Me(val admin: Boolean, val remaining: Int?, val expired: Boolean)

data class AccountInfo(
    val id: String,
    val username: String,
    val role: String,
    val templates: List<String>?,
    val disabled: Boolean,
    val lastLogin: Double?,
)

data class DeviceInfo(
    val id: String,
    val name: String,
    val status: String,
    val admin: Boolean,
    val addr: String,
    val templates: List<String>?,
)

data class TokenInfo(
    val id: String,
    val token: String,
    val label: String,
    val deviceId: String?,
    val deviceName: String,
    val quota: Int?,
    val used: Int,
    val expiresAt: Double?,
    val expired: Boolean,
    val exhausted: Boolean,
    val active: Boolean,
)

data class RemoteInfo(
    val status: String,
    val url: String,
    val provider: String,
    val error: String,
    val enableUrl: String,
)

class ApiException(message: String, val code: Int = 0) : IOException(message)

/**
 * 老版本缓存里没有 `random` 字段（升级前存的 TemplateDetail），
 * 这时按 key / input 名字兜底判断：种子类参数必须默认随机，否则一批 4 张会全命中缓存。
 */
internal fun inferParamRandom(obj: JSONObject, key: String, input: String): Boolean {
    if (!obj.isNull("random")) return obj.optBoolean("random")
    val name = "${key.substringAfterLast('.')} $input".lowercase()
    return name.contains("seed")
}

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
            URL("${base()}/workbench/api/me").openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return@withContext null
        }
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Cookie", "wb_session=$token")
            conn.responseCode
        } catch (e: IOException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    suspend fun sessionStatus(): Int? = sessionStatus(settings.sessionToken)

    private fun base(): String = Endpoints.activeBase(settings).trimEnd('/')

    private fun open(path: String, method: String = "GET", body: String? = null): HttpURLConnection =
        openAt(base(), path, method, body)

    /** 指定线路发请求（兜底重试时用）。 */
    private fun openAt(targetBase: String, path: String, method: String = "GET", body: String? = null): HttpURLConnection {
        val conn = URL("${targetBase.trimEnd('/')}$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 20000
        // 复用 TCP 连接：走 Tailscale 时每次新建连接都要多花一个 RTT
        conn.setRequestProperty("Connection", "keep-alive")
        conn.setRequestProperty("Accept", "application/json")
        if (settings.accessToken.isNotBlank()) {
            conn.setRequestProperty("X-Workbench-Token", settings.accessToken)
        }
        cookieHeader()?.let { conn.setRequestProperty("Cookie", it) }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        return conn
    }

    private fun readJson(conn: HttpURLConnection): JSONObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.headerFields.entries.firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
            ?.value
            ?.forEach { header ->
                Regex("wb_device=([0-9a-fA-F]{16})").find(header)?.let { settings.deviceCookie = it.groupValues[1] }
                Regex("wb_session=([0-9a-fA-F]+)").find(header)?.let { settings.sessionToken = it.groupValues[1] }
            }
        if (code !in 200..299) {
            val message = runCatching { JSONObject(text).optString("error") }.getOrNull()
            throw ApiException(message?.takeIf { it.isNotBlank() } ?: "HTTP $code", code)
        }
        return JSONObject(text.ifBlank { "{}" })
    }

    /**
     * 统一请求入口：当前线路（局域网 / Tailscale）网络出错时自动回退到主地址并重试一次。
     * 只对 GET 重试，避免 POST（生成 / 删除）被重复执行。
     */
    private suspend fun call(path: String, method: String = "GET", body: String? = null): JSONObject {
        // 等线路选完再发第一次请求，避免先打到慢线路上（最多等 1.5s）
        Endpoints.awaitReady()
        return try {
            readJson(open(path, method, body))
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            // 只对 GET 重试（POST 不能重复执行）：主地址 → 备用公网地址
            if (method != "GET") throw e
            for (target in Endpoints.retryBases(settings)) {
                try {
                    return readJson(openAt(target, path, method, body))
                } catch (e2: IOException) {
                    // 这条也不通，试下一条
                }
            }
            // 都失败：如果配了公网兜底，直接把当前线路切过去，后续请求不用再等超时
            Endpoints.useFallback(settings)
            throw e
        }
    }

    /** 账号密码登录：成功后服务端会下发 wb_session，readJson 会自动存进 Settings。 */
    suspend fun login(username: String, password: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("username", username).put("password", password).toString()
        val json = call("/workbench/api/login", "POST", body)
        json.optJSONObject("account")
    }

    /**
     * 退出登录：让服务端把这个会话删掉（这样它不会在服务端挂 30 天）。
     * session 显式传入：调用方会立刻清本地会话，不能指望发请求时 settings 里还有值。
     * 网络失败也直接返回 —— 本地清理照常进行。
     */
    suspend fun logout(session: String = settings.sessionToken) = withContext(Dispatchers.IO) {
        if (session.isBlank()) return@withContext
        runCatching {
            val conn = open("/workbench/api/logout", "POST", "{}")
            conn.setRequestProperty("Cookie", "wb_session=$session")
            readJson(conn)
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
            )
        }
        items to json.optBoolean("admin")
    }

    suspend fun template(id: String): TemplateDetail = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/templates/$id").getJSONObject("template")
        val params = json.optJSONObject("manifest")?.optJSONArray("params") ?: JSONArray()
        val specs = (0 until params.length()).map { i ->
            val p = params.getJSONObject(i)
            val options = p.optJSONArray("options")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList()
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
    ): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("template_id", templateId)
                put("batch", batch)
                // 「按这条再来一张」用它强制换种子，否则 ComfyUI 会直接命中缓存返回同一张
                put("vary_seed", varySeed)
                put("params", JSONObject(params.mapValues { it.value ?: "" }))
            }
            call("/workbench/api/generate", "POST", body.toString()).optString("run_id")
        }

    suspend fun run(id: String): RunInfo = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/runs/$id").getJSONObject("run")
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
        RunInfo(
            id = json.optString("id"),
            templateName = json.text("template_name"),
            status = json.text("status"),
            items = parsed,
        )
    }

    suspend fun cancel(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/runs/$id/cancel", "POST", "{}")
        Unit
    }

    suspend fun gallery(limit: Int = 60): List<GalleryRun> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/gallery?limit=$limit")
        val runs = json.optJSONArray("runs") ?: JSONArray()
        (0 until runs.length()).map { i ->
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
    }

    suspend fun runs(limit: Int = 30): List<QueueRun> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/runs?limit=$limit")
        val list = json.optJSONArray("runs") ?: JSONArray()
        (0 until list.length()).map { i ->
            val run = list.getJSONObject(i)
            QueueRun(
                id = run.optString("id"),
                templateName = run.optString("template_name"),
                status = run.optString("status"),
                createdAt = run.optDouble("created_at", 0.0),
                duration = run.optDouble("duration", -1.0).takeIf { it >= 0 },
                imageCount = run.optInt("image_count", 0),
                error = run.optString("error").takeIf { it.isNotBlank() && it != "null" },
                addr = run.optString("addr").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                token = run.optString("token").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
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
    ): PromptItem? = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("text", text)
            put("label", label)
            put("kind", kind)
            if (!template.isNullOrBlank()) put("template", template)
            if (shared != null) put("shared", shared)
        }
        val json = call("/workbench/api/prompts", "POST", body.toString())
        json.optJSONObject("prompt")?.let { parsePrompt(it) }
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
    }

    /** 改一条提示词：只提交传进来的字段（null = 不改）。 */
    suspend fun updatePrompt(
        id: String,
        text: String? = null,
        label: String? = null,
        kind: String? = null,
        shared: Boolean? = null,
    ): PromptItem? = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (text != null) put("text", text)
            if (label != null) put("label", label)
            if (kind != null) put("kind", kind)
            if (shared != null) put("shared", shared)
        }
        val json = call("/workbench/api/prompts/$id", "PATCH", body.toString())
        json.optJSONObject("prompt")?.let { parsePrompt(it) }
    }

    suspend fun deletePrompt(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/prompts/$id", "DELETE")
        Unit
    }

    private fun parsePrompt(item: JSONObject): PromptItem {
        val created = item.optDouble("created_at", 0.0)
        val updated = item.optDouble("updated_at", 0.0)
        return PromptItem(
            id = item.optString("id"),
            text = item.text("text"),
            label = item.text("label"),
            template = item.text("template"),
            kind = item.text("kind").ifBlank { "positive" },
            shared = item.optBoolean("shared"),
            createdAt = created,
            // 老数据没有 updated_at：退回 created_at，界面不要显示 1970
            updatedAt = updated.takeIf { it > 0.0 } ?: created,
        )
    }

    suspend fun me(): Me = withContext(Dispatchers.IO) {        val json = call("/workbench/api/me")
        val limit = json.optJSONObject("limit")
        Me(
            admin = json.optBoolean("admin"),
            remaining = limit?.optInt("remaining", -1)?.takeIf { it >= 0 },
            expired = limit?.optBoolean("expired") ?: false,
        )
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
        call("/workbench/api/accounts/$id", "PATCH", body.toString())
        Unit
    }

    suspend fun deleteAccount(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/accounts/$id", "DELETE")
        Unit
    }

    suspend fun devices(): List<DeviceInfo> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/devices")
        val list = json.optJSONArray("devices") ?: JSONArray()
        (0 until list.length()).map { i ->
            val item = list.getJSONObject(i)
            val templates = item.optJSONArray("templates")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }
            DeviceInfo(
                id = item.optString("id"),
                name = item.optString("name"),
                status = item.optString("status"),
                admin = item.optBoolean("admin"),
                addr = item.optString("addr"),
                templates = templates,
            )
        }
    }

    suspend fun deviceAction(id: String, action: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/devices/$id/$action", "POST", "{}")
        Unit
    }

    suspend fun updateDevice(
        id: String,
        admin: Boolean? = null,
        templates: List<String>? = null,
        allTemplates: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject()
        if (admin != null) body.put("admin", admin)
        // allTemplates 必须显式发 null，否则后端认为“这个字段没改”
        when {
            allTemplates -> body.put("templates", JSONObject.NULL)
            templates != null -> body.put("templates", JSONArray(templates))
        }
        call("/workbench/api/devices/$id", "PATCH", body.toString())
        Unit
    }

    suspend fun deleteDevice(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/devices/$id", "DELETE")
        Unit
    }

    suspend fun tokens(): Pair<List<TokenInfo>, String> = withContext(Dispatchers.IO) {
        val json = call("/workbench/api/tokens")
        val list = json.optJSONArray("tokens") ?: JSONArray()
        val tokens = (0 until list.length()).map { i ->
            val item = list.getJSONObject(i)
            TokenInfo(
                id = item.optString("id"),
                token = item.optString("token"),
                label = item.text("label"),
                deviceId = item.text("device_id").takeIf { it.isNotBlank() },
                deviceName = item.text("device_name"),
                quota = item.optInt("quota", -1).takeIf { it >= 0 },
                used = item.optInt("used"),
                expiresAt = item.optDouble("expires_at", 0.0).takeIf { it > 0 },
                expired = item.optBoolean("expired"),
                exhausted = item.optBoolean("exhausted"),
                active = item.optBoolean("active"),
            )
        }
        tokens to json.text("link")
    }

    suspend fun createToken(token: String, label: String, days: Int?, images: Int?) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("token", token)
            put("label", label)
            if (days != null) put("days", days)
            if (images != null) put("images", images)
        }
        call("/workbench/api/tokens", "POST", body.toString())
        Unit
    }

    suspend fun resetToken(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/tokens/$id/reset", "POST", "{}")
        Unit
    }

    suspend fun clearTokenUsage(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/tokens/$id/clear-usage", "POST", "{}")
        Unit
    }

    suspend fun deleteToken(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/tokens/$id", "DELETE")
        Unit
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
        call("/workbench/api/templates/$id", "PATCH", JSONObject().put("name", name).toString())
        Unit
    }

    suspend fun deleteTemplate(id: String) = withContext(Dispatchers.IO) {
        call("/workbench/api/templates/$id", "DELETE")
        Unit
    }

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        runCatching { call("/workbench/api/health") }.isSuccess
    }

    data class PairState(
        val approved: Boolean,
        val blocked: String?,
        val name: String?,
        val needToken: Boolean,
        val reapply: Boolean = false,
    )

    private fun parsePair(json: JSONObject) = PairState(
        approved = json.optBoolean("approved"),
        blocked = json.optString("blocked").takeIf { it.isNotBlank() } ?: json.optString("error").takeIf { it.isNotBlank() },
        name = json.optString("name").takeIf { it.isNotBlank() },
        needToken = json.optBoolean("need_token"),
        reapply = json.optBoolean("reapply"),
    )

    suspend fun pair(access: String? = null): PairState = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { if (!access.isNullOrBlank()) put("access", access) }
        parsePair(call("/workbench/api/pair", "POST", body.toString()))
    }

    /** 被管理员拒绝过的设备重新排队（rejected -> pending），管理员会在设备授权里重新看到它。 */
    suspend fun reapplyPair(): PairState = withContext(Dispatchers.IO) {
        parsePair(call("/workbench/api/pair/reapply", "POST", "{}"))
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

    suspend fun toggleFavorite(image: ImageRef, on: Boolean): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("filename", image.filename)
            put("subfolder", image.subfolder)
            put("type", image.type)
            put("on", on)
        }
        call("/workbench/api/favorites", "POST", body.toString()).optBoolean("on")
    }

    suspend fun uploadImage(bytes: ByteArray, filename: String, mime: String): String = withContext(Dispatchers.IO) {
        val boundary = "----wb${System.currentTimeMillis()}"
        val conn = URL("${base()}/workbench/api/upload").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 8000
        conn.readTimeout = 60000
        conn.doOutput = true
        if (settings.accessToken.isNotBlank()) conn.setRequestProperty("X-Workbench-Token", settings.accessToken)
        cookieHeader()?.let { conn.setRequestProperty("Cookie", it) }
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        val output = conn.outputStream
        output.write(("--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"image\"; filename=\"$filename\"\r\n" +
            "Content-Type: $mime\r\n\r\n").toByteArray(StandardCharsets.UTF_8))
        output.write(bytes)
        output.write("\r\n--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
        output.write("Content-Disposition: form-data; name=\"type\"\r\n\r\ninput\r\n".toByteArray(StandardCharsets.UTF_8))
        output.write("--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
        output.close()
        val json = readJson(conn)
        json.optString("name").ifBlank { throw ApiException("上传失败：服务器没有返回文件名") }
    }

    suspend fun download(image: ImageRef): ByteArray = withContext(Dispatchers.IO) {
        val conn = URL(downloadUrl(image)).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 60000
        if (settings.accessToken.isNotBlank()) conn.setRequestProperty("X-Workbench-Token", settings.accessToken)
        cookieHeader()?.let { conn.setRequestProperty("Cookie", it) }
        if (conn.responseCode !in 200..299) throw ApiException("下载失败（HTTP ${conn.responseCode}）")
        conn.inputStream.use { it.readBytes() }
    }

    /** 加载图片时也要带的身份头：图片接口和 JSON 接口一样要鉴权。 */
    /** 账户会话 + 旧设备 cookie 一起带上（服务端只认会话） */
    private fun cookieHeader(): String? = buildList {
        if (settings.sessionToken.isNotBlank()) add("wb_session=${settings.sessionToken}")
        if (settings.deviceCookie.isNotBlank()) add("wb_device=${settings.deviceCookie}")
    }.takeIf { it.isNotEmpty() }?.joinToString("; ")

    fun authHeaders(): Map<String, String> = buildMap {
        if (settings.accessToken.isNotBlank()) put("X-Workbench-Token", settings.accessToken)
        cookieHeader()?.let { put("Cookie", it) }
    }

    /**
     * 当前线路 + 身份指纹：给 Coil 的 ImageRequest 当缓存 key。
     * 切局域网/Tailscale 或换服务器、换令牌以后，同一张缩略图必须按新地址重新请求。
     */
    fun requestIdentity(): String =
        "${base()}|${settings.accessToken}|${settings.deviceCookie}"

    fun imageUrl(image: ImageRef, width: Int? = null): String {
        val query = buildString {
            append("filename=").append(enc(image.filename))
            append("&subfolder=").append(enc(image.subfolder))
            append("&type=").append(enc(image.type.ifBlank { "output" }))
            if (width != null) append("&w=").append(width)
            // 与网页端一致的版本号：同名文件被重写后不会继续吃 Coil 的旧缓存
            if (image.mtime > 0) append("&v=").append(image.mtime)
        }
        return "${base()}/workbench/api/image?$query"
    }

    fun downloadUrl(image: ImageRef): String {
        val query = buildString {
            append("filename=").append(enc(image.filename))
            append("&subfolder=").append(enc(image.subfolder))
            append("&type=").append(enc(image.type.ifBlank { "output" }))
        }
        return "${base()}/workbench/api/download?$query"
    }

    private fun parseImage(obj: JSONObject) = ImageRef(
        filename = obj.optString("filename"),
        subfolder = obj.optString("subfolder"),
        type = obj.optString("type", "output"),
        mtime = obj.optLong("mtime", 0L),
    )

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    /** JSONObject.optString 对 JSON null 会返回字面量 "null"，这里统一当成空串。 */
    private fun JSONObject.text(key: String): String =
        optString(key).takeIf { it.isNotBlank() && it != "null" }.orEmpty()
}
