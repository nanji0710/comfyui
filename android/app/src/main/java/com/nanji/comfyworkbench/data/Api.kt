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

data class ImageRef(val filename: String, val subfolder: String, val type: String)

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
    val options: List<String>,
    val multiline: Boolean,
    val integer: Boolean,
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
    val templateName: String,
    val createdAt: Double,
    val images: List<ImageRef>,
    val prompt: String,
)

data class Me(val admin: Boolean, val remaining: Int?, val expired: Boolean)

data class DeviceInfo(
    val id: String,
    val name: String,
    val status: String,
    val admin: Boolean,
    val addr: String,
    val templates: List<String>?,
)

class ApiException(message: String) : IOException(message)

class WorkbenchApi(private val settings: Settings) {

    private fun base(): String = settings.baseUrl.trimEnd('/')

    private fun open(path: String, method: String = "GET", body: String? = null): HttpURLConnection {
        val conn = URL("${base()}$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 20000
        conn.setRequestProperty("Accept", "application/json")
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
        if (code !in 200..299) {
            val message = runCatching { JSONObject(text).optString("error") }.getOrNull()
            throw ApiException(message?.takeIf { it.isNotBlank() } ?: "HTTP $code")
        }
        return JSONObject(text.ifBlank { "{}" })
    }

    suspend fun templates(): Pair<List<TemplateInfo>, Boolean> = withContext(Dispatchers.IO) {
        val json = readJson(open("/workbench/api/templates"))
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
        val json = readJson(open("/workbench/api/templates/$id")).getJSONObject("template")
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
                options = options,
                multiline = p.optBoolean("multiline"),
                integer = p.optBoolean("integer"),
            )
        }
        TemplateDetail(
            id = json.optString("id"),
            name = json.optString("name"),
            params = specs,
            source = json.optString("source").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun generate(templateId: String, params: Map<String, Any?>, batch: Int): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("template_id", templateId)
                put("batch", batch)
                put("params", JSONObject(params.mapValues { it.value ?: "" }))
            }
            readJson(open("/workbench/api/generate", "POST", body.toString())).optString("run_id")
        }

    suspend fun run(id: String): RunInfo = withContext(Dispatchers.IO) {
        val json = readJson(open("/workbench/api/runs/$id")).getJSONObject("run")
        val items = json.optJSONArray("items") ?: JSONArray()
        val parsed = (0 until items.length()).map { i ->
            val item = items.getJSONObject(i)
            val images = item.optJSONArray("images")?.let { arr -> (0 until arr.length()).map { k -> parseImage(arr.getJSONObject(k)) } } ?: emptyList()
            RunItem(
                index = item.optInt("index", i),
                status = item.optString("status"),
                error = item.optString("error").takeIf { it.isNotBlank() },
                images = images,
            )
        }
        RunInfo(
            id = json.optString("id"),
            templateName = json.optString("template_name"),
            status = json.optString("status"),
            items = parsed,
        )
    }

    suspend fun cancel(id: String) = withContext(Dispatchers.IO) {
        readJson(open("/workbench/api/runs/$id/cancel", "POST", "{}"))
        Unit
    }

    suspend fun gallery(limit: Int = 60): List<GalleryRun> = withContext(Dispatchers.IO) {
        val json = readJson(open("/workbench/api/gallery?limit=$limit"))
        val runs = json.optJSONArray("runs") ?: JSONArray()
        (0 until runs.length()).map { i ->
            val run = runs.getJSONObject(i)
            val images = run.optJSONArray("images")?.let { arr -> (0 until arr.length()).map { k -> parseImage(arr.getJSONObject(k)) } } ?: emptyList()
            GalleryRun(
                id = run.optString("id"),
                templateName = run.optString("template_name"),
                createdAt = run.optDouble("created_at", 0.0),
                images = images,
                prompt = run.optString("prompt"),
            )
        }
    }

    suspend fun me(): Me = withContext(Dispatchers.IO) {
        val json = readJson(open("/workbench/api/me"))
        val limit = json.optJSONObject("limit")
        Me(
            admin = json.optBoolean("admin"),
            remaining = limit?.optInt("remaining", -1)?.takeIf { it >= 0 },
            expired = limit?.optBoolean("expired") ?: false,
        )
    }

    suspend fun status(): JSONObject = withContext(Dispatchers.IO) {
        readJson(open("/workbench/api/status"))
    }

    suspend fun devices(): List<DeviceInfo> = withContext(Dispatchers.IO) {
        val json = readJson(open("/workbench/api/devices"))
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

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        runCatching { readJson(open("/workbench/api/health")) }.isSuccess
    }

    fun imageUrl(image: ImageRef, width: Int? = null): String {
        val query = buildString {
            append("filename=").append(enc(image.filename))
            append("&subfolder=").append(enc(image.subfolder))
            append("&type=").append(enc(image.type.ifBlank { "output" }))
            if (width != null) append("&w=").append(width)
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
    )

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}
