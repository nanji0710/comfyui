package com.nanji.comfyworkbench.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("workbench", Context.MODE_PRIVATE)

    /**
     * 小黑盒安装身份：随机 ID + 随机密钥，保存在 noBackupFilesDir（不参与系统备份/换机迁移）。
     * 同一次安装内长期不变，所以工作台账号被顶号、重新登录都复用同一个小黑盒档案；
     * 卸载重装或清除 App 数据后文件消失，会生成新身份，强制重新登录小黑盒。
     */
    private val xhhInstallIdentity: Pair<String, String> =
        loadOrCreateXhhInstallIdentity(context.applicationContext ?: context)
    val xhhInstallId: String get() = xhhInstallIdentity.first
    val xhhInstallKey: String get() = xhhInstallIdentity.second

    init {
        val edits = prefs.edit()
        // V3 暗房视觉默认深色：升级后把旧版「跟随系统」一次性切到深色，用户仍可在我的页改回。
        if (!prefs.getBoolean("v3_dark_default_applied", false)) {
            val legacyTheme = prefs.getString("theme_mode", null)
            if (legacyTheme == null || legacyTheme == "system") {
                edits.putString("theme_mode", "dark")
            }
            edits.putBoolean("v3_dark_default_applied", true)
        }
        // 旧版本明文保存过密码，升级后立即删除，之后也不再保存密码
        if (prefs.contains("saved_password")) edits.remove("saved_password")
        // 旧版本静态 access_token 不再作为凭据发送，直接清掉
        if (prefs.contains("access_token")) edits.remove("access_token")
        // 服务端 LAN 入口已强制 HTTPS：旧的 http 地址迁移成 https，避免升级后直接断连
        for (key in listOf("base_url", "lan_url", "fallback_url")) {
            val value = prefs.getString(key, null)?.trim().orEmpty()
            if (value.startsWith("http://", ignoreCase = true)) {
                edits.putString(key, "https://" + value.substring("http://".length).trimEnd('/'))
            }
        }
        // 旧版本没有固定 server_id 的会话/设备凭据无法证明属于哪台服务器：全部作废，要求重新登录。
        val hasOldCredential = !prefs.getString("session_token", "").isNullOrBlank() ||
            !prefs.getString("known_accounts", "").isNullOrBlank()
        val invalidateLegacyCredential = hasOldCredential && prefs.getString("server_id", "").isNullOrBlank()
        if (invalidateLegacyCredential) {
            edits.remove("session_token")
            edits.remove("known_accounts")
            edits.remove("cert_pins")
            edits.remove("lan_url")
        }
        // 旧版明文会话令牌迁移到 Android Keystore 加密存储；已作废的旧凭据不得再被迁移写回。
        if (!invalidateLegacyCredential) {
            val legacyToken = prefs.getString("session_token", null).orEmpty()
            if (legacyToken.isNotBlank() && !LocalSecretBox.isEncrypted(legacyToken)) {
                val encrypted = runCatching { LocalSecretBox.encrypt(legacyToken) }.getOrNull()
                if (!encrypted.isNullOrBlank()) {
                    edits.putString("session_token", encrypted)
                } else {
                    // Keystore 不可用时不把明文 token 留在磁盘上，要求重新登录。
                    edits.remove("session_token")
                    edits.remove("session_saved_at")
                }
            }
            val legacyAccounts = prefs.getString("known_accounts", null).orEmpty()
            if (legacyAccounts.isNotBlank()) {
                val parsed = runCatching { JSONArray(legacyAccounts) }
                if (parsed.isFailure) {
                    // 损坏的旧数据结构不能原样留在磁盘上，避免明文令牌残留。
                    edits.remove("known_accounts")
                } else {
                    val arr = parsed.getOrThrow()
                    val needsMigration = (0 until arr.length()).any { i ->
                        val token = arr.optJSONObject(i)?.optString("t").orEmpty()
                        token.isNotBlank() && !LocalSecretBox.isEncrypted(token)
                    }
                    if (needsMigration) {
                        val converted = runCatching {
                            for (i in 0 until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                val token = item.optString("t").orEmpty()
                                if (token.isNotBlank() && !LocalSecretBox.isEncrypted(token)) {
                                    item.put("t", LocalSecretBox.encrypt(token))
                                }
                            }
                            arr.toString()
                        }.getOrNull()
                        if (converted != null) {
                            edits.putString("known_accounts", converted)
                        } else {
                            // 解析或加密失败时同样不保留旧明文账号令牌。
                            edits.remove("known_accounts")
                        }
                    }
                }
            }
        }
        edits.apply()
        // 新建 Settings 实例时清空进程级令牌缓存；旧实例下次读取会从 prefs 重载，避免并发实例看到旧会话。
        synchronized(tokenLock) {
            cachedToken = null
            cachedTokenReady = false
        }
    }

    /** 主地址（HTTPS）。改变主地址时清除旧服务器的所有凭据与自动发现的局域网地址。 */
    var baseUrl: String
        get() = UrlPolicy.normalize(prefs.getString("base_url", null) ?: DEFAULT_BASE)
            .ifBlank { DEFAULT_BASE }
        set(value) {
            val normalized = UrlPolicy.normalize(value)
            if (normalized.isBlank()) return
            val previous = baseUrl
            if (normalized != previous) clearServerBinding()
            prefs.edit().putString("base_url", normalized).apply()
        }

    /**
     * 局域网地址（HTTPS，只允许私网 IP 或用户手动填入的 https 地址）。
     * 留空 = 自动探测：App 会通过主地址读一次 `/api/info` 的 `lan_ip`，存到这里。
     * 它只是同一台服务器的一条备选线路，变化不影响主地址会话与已固定证书。
     */
    var lanUrl: String
        get() = UrlPolicy.normalize(prefs.getString("lan_url", "").orEmpty())
        set(value) {
            val normalized = UrlPolicy.normalize(value)
            val edits = prefs.edit()
            if (normalized.isBlank()) edits.remove("lan_url") else edits.putString("lan_url", normalized)
            edits.apply()
        }

    /** 自动发现（/api/info 校验 server_id 后）更新 LAN 地址，不触发用户换服登出。 */
    fun setDiscoveredLanUrl(value: String) {
        val normalized = UrlPolicy.normalize(value)
        val edits = prefs.edit()
        if (normalized.isBlank()) edits.remove("lan_url") else edits.putString("lan_url", normalized)
        edits.apply()
    }

    /** 自动切换线路：同一 Wi-Fi 走局域网，否则走主地址（Tailscale）。 */
    var autoRoute: Boolean
        get() = prefs.getBoolean("auto_route", true)
        set(value) {
            prefs.edit().putBoolean("auto_route", value).apply()
        }

    /** 打开 App 时自动检查更新（只请求 GitHub 上的 version.json）。 */
    var autoCheckUpdate: Boolean
        get() = prefs.getBoolean("auto_check_update", true)
        set(value) {
            prefs.edit().putBoolean("auto_check_update", value).apply()
        }

    /** 主题外观：system 跟随系统 / light 浅色 / dark 深色（V3 暗房视觉默认深色）。 */
    var themeMode: String
        get() = prefs.getString("theme_mode", "dark").orEmpty().let {
            if (it == "light" || it == "dark" || it == "system") it else "dark"
        }
        set(value) {
            prefs.edit().putString("theme_mode", if (value == "light" || value == "dark") value else "system").apply()
        }

    /** 旧版访问口令：已废弃且不再随请求发送，保留属性仅作兼容占位。 */
    var accessToken: String
        get() = ""
        set(value) {
            prefs.edit().remove("access_token").apply()
        }

    /** 当前是否有可用于冷启动自动恢复登录的会话；是否过期由服务端 30 天滑动会话判定。 */
    fun hasStoredSession(): Boolean =
        sessionToken.isNotBlank() && serverId.isNotBlank() && baseUrl.isNotBlank()

    /** 登录后服务端下发的会话 Cookie（账户身份；所有权限都由它决定）。
     *  缓存放在进程级：Activity 重建/多个 Settings 实例共享同一份 prefs，避免旧实例拿着旧令牌轮询。 */
    private fun readSessionToken(): String = synchronized(tokenLock) {
        if (!cachedTokenReady) {
            cachedToken = LocalSecretBox.decrypt(prefs.getString("session_token", "").orEmpty())
            cachedTokenReady = true
        }
        cachedToken.orEmpty()
    }

    var sessionToken: String
        get() = readSessionToken()
        set(value) {
            synchronized(tokenLock) {
                val previous = readSessionToken()
                val edit = prefs.edit()
                if (value.isBlank()) {
                    edit.remove("session_token").remove("session_saved_at")
                } else {
                    val encrypted = LocalSecretBox.encrypt(value)
                    edit.putString("session_token", encrypted)
                    if (value != previous) edit.putLong("session_saved_at", System.currentTimeMillis())
                }
                edit.apply()
                cachedToken = value
                cachedTokenReady = true
            }
        }


    /**
     * 备用线路：主地址（Tailscale）连不上时自动切过去，通常是 Tailscale Funnel 的固定公网地址。
     * 留空 = 关闭兜底。
     */
    var fallbackUrl: String
        get() = UrlPolicy.normalize(prefs.getString("fallback_url", DEFAULT_FALLBACK).orEmpty())
        set(value) {
            val normalized = UrlPolicy.normalize(value)
            val previous = fallbackUrl
            prefs.edit().putString("fallback_url", normalized).apply()
            if (normalized != previous) {
                // 备用地址换了主机：凭据与固定证书都只属于旧地址，必须作废。
                clearCredentials()
                clearCertPins()
            }
        }

    /** 上次登录用的用户名：下次打开 App 预填在登录页里（不保存密码） */
    var savedUsername: String
        get() = prefs.getString("saved_username", "").orEmpty()
        set(value) {
            prefs.edit().putString("saved_username", value.trim()).apply()
        }

    /** 仅为兼容旧调用保留：永远返回空串且拒绝写入，密码绝不落盘。 */
    var savedPassword: String
        get() = ""
        set(value) {
            prefs.edit().remove("saved_password").apply()
        }

    /** 当前服务器 `/api/health` 返回的 server_id，用于校验证书之外的服务端身份。 */
    var serverId: String
        get() = prefs.getString("server_id", "").orEmpty()
        set(value) {
            prefs.edit().putString("server_id", value.trim()).apply()
        }

    /** 证书固定（TOFU）：按 host 保存公钥 SPKI SHA-256（兼容旧版整张证书指纹），附带到期时间。 */
    fun certPinFor(host: String): String? = synchronized(pinLock) {
        val key = host.trim().lowercase()
        if (key.isBlank()) return@synchronized null
        val raw = prefs.getString("cert_pins", "").orEmpty()
        if (raw.isBlank()) return@synchronized null
        runCatching {
            JSONObject(raw).optString(key).takeIf { it.isNotBlank() }
        }.getOrNull()?.let { parsePin(it).first }
    }

    private fun parsePin(raw: String): Pair<String, Long> {
        val parts = raw.split("|", limit = 2)
        val fingerprint = parts[0].trim()
        val notAfter = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
        return fingerprint to notAfter
    }

    /** 返回 (pin 值，新格式带 spki: 前缀，旧格式为整张证书指纹；证书到期 epoch 秒)。 */
    fun certPinRecord(host: String): Pair<String, Long>? = synchronized(pinLock) {
        val key = host.trim().lowercase()
        if (key.isBlank()) return@synchronized null
        val raw = prefs.getString("cert_pins", "").orEmpty()
        if (raw.isBlank()) return@synchronized null
        val value = runCatching { JSONObject(raw).optString(key) }.getOrNull().orEmpty()
        if (value.isBlank()) return@synchronized null
        parsePin(value).takeIf { it.first.isNotBlank() }
    }

    fun certPinMatches(fingerprint: String): Boolean = certPinMatchesAny(listOf(fingerprint))

    /** 无 host 回调只能按候选值比对任意一条未过期 pin（SPKI 或旧版整张证书指纹）。 */
    fun certPinMatchesAny(candidates: Collection<String>): Boolean = synchronized(pinLock) {
        val wanted = candidates.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty()) return@synchronized false
        val raw = prefs.getString("cert_pins", "").orEmpty()
        if (raw.isBlank()) return@synchronized false
        val now = System.currentTimeMillis() / 1000
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().any { key ->
                val value = obj.optString(key)
                val (pinned, notAfter) = parsePin(value)
                pinned.lowercase() in wanted && (notAfter <= 0L || notAfter > now)
            }
        }.getOrDefault(false)
    }

    /** 该主机是否曾通过系统 CA 校验（用于禁止之后降级为自签证书）。 */
    fun isSystemTrustedHost(host: String): Boolean = synchronized(pinLock) {
        val key = host.trim().lowercase()
        if (key.isBlank()) return@synchronized false
        val raw = prefs.getString("system_trusted_hosts", "").orEmpty()
        if (raw.isBlank()) return@synchronized false
        runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).any { i -> arr.optString(i).trim().lowercase() == key }
        }.getOrDefault(false)
    }

    fun markSystemTrustedHost(host: String) {
        synchronized(pinLock) {
            val key = host.trim().lowercase()
            if (key.isBlank()) return
            val raw = prefs.getString("system_trusted_hosts", "").orEmpty()
            val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
            if ((0 until arr.length()).any { i -> arr.optString(i).trim().lowercase() == key }) return
            arr.put(key)
            prefs.edit().putString("system_trusted_hosts", arr.toString()).apply()
        }
    }

    fun forgetCertPin(host: String) {
        synchronized(pinLock) {
            val key = host.trim().lowercase()
            if (key.isBlank()) return
            val raw = prefs.getString("cert_pins", "").orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
            if (!obj.has(key)) return
            obj.remove(key)
            prefs.edit().putString("cert_pins", obj.toString()).apply()
        }
    }

    /** 受信任线路从 /api/health 取到的 LAN 证书 SPKI，绑定到当前 server_id。 */
    fun serverLanSpkiFor(serverId: String): String {
        val id = serverId.trim()
        if (id.isBlank()) return ""
        val raw = prefs.getString("server_lan_spki", "").orEmpty()
        val parts = raw.split("|", limit = 2)
        if (parts.size != 2 || parts[0].trim() != id) return ""
        return parts[1].trim().lowercase()
    }

    fun rememberServerLanSpki(serverId: String, spki: String) {
        val id = serverId.trim()
        val fp = spki.trim().lowercase()
        if (id.isBlank() || !Regex("^[0-9a-f]{64}$").matches(fp)) return
        val value = "$id|$fp"
        if (prefs.getString("server_lan_spki", "") == value) return
        prefs.edit().putString("server_lan_spki", value).apply()
    }

    fun rememberCertPin(host: String, pinValue: String, notAfter: Long = 0L) {
        synchronized(pinLock) {
            val key = host.trim().lowercase()
            if (key.isBlank() || pinValue.isBlank()) return
            val raw = prefs.getString("cert_pins", "").orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            val value = "$pinValue|$notAfter"
            if (obj.optString(key) == value) return
            obj.put(key, value)
            prefs.edit().putString("cert_pins", obj.toString()).apply()
        }
    }

    /**
     * 明确的用户操作：遗忘固定证书并同时退出当前服务器身份（session/server_id/已验证线路），
     * 必须重新登录并由新的 health 校验固定新证书；绝不让仍有效的旧会话直接连向新证书。
     */
    fun resetCertPins() {
        clearCertPins()
        clearCredentials()
    }

    private fun clearCertPins() {
        synchronized(pinLock) {
            prefs.edit().remove("cert_pins").remove("system_trusted_hosts").apply()
        }
    }

    /** 本机登录过的账号（用户名 + 会话令牌 + 角色），用来在设置页里快捷切换 */
    fun knownAccounts(): List<Triple<String, String, String>> = synchronized(accountsLock) {
        val raw = prefs.getString("known_accounts", "").orEmpty()
        if (raw.isBlank()) return@synchronized emptyList()
        runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val user = o.optString("u")
                val token = LocalSecretBox.decrypt(o.optString("t"))
                if (user.isBlank() || token.isBlank()) null else Triple(user, token, o.optString("r", "user"))
            }
        }.getOrDefault(emptyList())
    }

    fun rememberAccount(username: String, token: String, role: String) {
        if (username.isBlank() || token.isBlank()) return
        synchronized(accountsLock) {
            val list = knownAccounts().filterNot { it.first.equals(username, ignoreCase = true) } +
                Triple(username, token, role)
            val arr = JSONArray()
            list.forEach { (u, t, r) ->
                arr.put(JSONObject().put("u", u).put("t", LocalSecretBox.encrypt(t)).put("r", r))
            }
            prefs.edit().putString("known_accounts", arr.toString()).apply()
        }
    }

    fun forgetAccount(username: String) {
        synchronized(accountsLock) {
            val list = knownAccounts().filterNot { it.first.equals(username, ignoreCase = true) }
            val arr = JSONArray()
            list.forEach { (u, t, r) ->
                arr.put(JSONObject().put("u", u).put("t", LocalSecretBox.encrypt(t)).put("r", r))
            }
            prefs.edit().putString("known_accounts", arr.toString()).apply()
        }
    }

    fun tokenFor(username: String): String? =
        knownAccounts().firstOrNull { it.first.equals(username, ignoreCase = true) }?.second

    /** 清除当前服务器的所有凭据（不下线服务端会话时用于服务器切换/本地退出）。 */
    fun clearCredentials() {
        synchronized(tokenLock) {
            cachedToken = ""
            cachedTokenReady = true
        }
        prefs.edit()
            .remove("session_token")
            .remove("session_saved_at")
            .remove("known_accounts")
            .remove("access_token")
            .remove("saved_password")
            .remove("server_id")
            .remove("server_lan_spki")
            .apply()
        Endpoints.resetVerification()
    }

    /** 换服务器：清凭据 + 清备用/自动发现的局域网地址 + 清旧服务器证书信任。 */
    fun clearServerBinding() {
        clearCredentials()
        clearCertPins()
        // 用空串覆盖，避免 getter 的默认备用地址又把旧绑定带回来
        prefs.edit()
            .putString("lan_url", "")
            .putString("fallback_url", "")
            .apply()
    }

    /**
     * 统一保存主/备用/局域网地址：
     * - 主地址变化：切换服务器，清所有凭据、证书 pin、旧的 lan/fallback 绑定；
     * - 仅备用或局域网变化：只是同一台服务器的其它线路，保留登录会话与已固定证书；
     * - 返回是否清除了旧服务器绑定，调用方据此决定是否回登录页。
     */
    fun updateServerAddresses(base: String, fallback: String, lan: String): Boolean {
        val nb = UrlPolicy.normalize(base)
        if (nb.isBlank()) return false
        val nf = UrlPolicy.normalize(fallback)
        val nl = UrlPolicy.normalize(lan)
        val baseChanged = nb != baseUrl
        if (baseChanged) {
            clearCredentials()
            clearCertPins()
        }
        prefs.edit()
            .putString("base_url", nb)
            .putString("fallback_url", nf)
            .putString("lan_url", nl)
            .apply()
        return baseChanged
    }

    /** 缓存隔离键：服务器地址 + 账号名。 */
    fun cacheKey(): String = "${baseUrl}|${savedUsername.trim().lowercase()}"

    /** 线路选择：auto = 优先 Tailscale、慢/不通时自动切公网；fallback = 手动强制走公网兜底 */
    var routeMode: String
        get() = prefs.getString("route_mode", "auto").orEmpty()
        set(value) {
            prefs.edit().putString("route_mode", if (value == "fallback") "fallback" else "auto").apply()
        }

    companion object {
        /** 进程级证书 pin 读写锁：OkHttp/Coil 与页面各自创建的 Settings 实例共用同一份 prefs。 */
        private val pinLock = Any()
        private val tokenLock = Any()
        private val accountsLock = Any()
        @Volatile
        private var cachedToken: String? = null
        @Volatile
        private var cachedTokenReady: Boolean = false
        const val DEFAULT_BASE = ""
        const val DEFAULT_FALLBACK = ""
    }
}

private val XHH_INSTALL_ID_RE = Regex("^[0-9a-f]{16,64}$")
private val XHH_INSTALL_KEY_RE = Regex("^[0-9a-f]{32,128}$")

private fun randomHex(bytes: Int): String {
    val buf = ByteArray(bytes)
    SecureRandom().nextBytes(buf)
    return buildString(bytes * 2) {
        for (b in buf) {
            val v = b.toInt() and 0xff
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0f])
        }
    }
}

private fun loadOrCreateXhhInstallIdentity(context: Context): Pair<String, String> {
    val dir = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
    val file = File(dir, "xhh-install.json")
    val existing = runCatching {
        if (!file.isFile) {
            null
        } else {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val id = obj.optString("install_id").trim().lowercase()
            val key = obj.optString("install_key").trim().lowercase()
            if (XHH_INSTALL_ID_RE.matches(id) && XHH_INSTALL_KEY_RE.matches(key)) id to key else null
        }
    }.getOrNull()
    if (existing != null) return existing
    val id = randomHex(16)
    val key = randomHex(32)
    runCatching {
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, "xhh-install.json.tmp")
        tmp.writeText(
            JSONObject().put("install_id", id).put("install_key", key).toString(),
            Charsets.UTF_8,
        )
        runCatching {
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
        }
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }
    return id to key
}

