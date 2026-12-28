package com.nanji.comfyworkbench.data

import java.net.URI
import java.net.URL

/**
 * 服务器地址策略：只接受 HTTPS。
 * - 无协议输入补 https://；
 * - 明确写了 http:// 的一律拒绝（返回空串），不再静默降级到明文；
 * - 已保存的旧 http 地址在 Settings 初始化时迁移为 https://。
 */
object UrlPolicy {
    fun normalize(raw: String): String {
        val text = raw.trim()
        if (text.isBlank()) return ""
        val lower = text.lowercase()
        val candidate = when {
            lower.startsWith("https://") -> text
            lower.startsWith("http://") -> return ""
            else -> "https://$text"
        }
        val normalized = candidate.trimEnd('/')
        return if (isHttps(normalized)) normalized else ""
    }

    fun isHttps(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (!lower.startsWith("https://")) return false
        return runCatching {
            val uri = URI(url.trim())
            !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun hostOf(url: String): String = runCatching {
        URL(url).host.orEmpty().lowercase()
    }.getOrDefault("")

    fun portOf(url: String): Int = runCatching {
        val port = URL(url).port
        if (port > 0) port else 443
    }.getOrDefault(443)

    /** 私有/本机/Tailscale 地址：仅这类地址允许首次连接时固定自签证书（TOFU）。 */
    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().lowercase().removeSurrounding("[", "]")
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".ts.net")) return true
        if (h.contains(":")) return h == "::1" || h.startsWith("fd7a:115c:a1e0:")
        // 必须是严格的四段十进制 IPv4 字面量；不能把 198.51.100.1.example.com 中的非数字标签丢掉
        val parts = h.split('.')
        if (parts.size != 4) return false
        val nums = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return false
            val value = part.toInt()
            if (value !in 0..255) return false
            value
        }
        val (a, b) = nums[0] to nums[1]
        return a == 127 || a == 10 ||
            (a == 192 && b == 168) ||
            (a == 172 && b in 16..31) ||
            (a == 100 && b in 64..127)
    }

    /** 严格解析 IPv4 字面量并限定 RFC1918 私网段（供服务端上报的 lan_ip 校验）。 */
    fun parsePrivateLanIpv4(value: String): String? {
        val text = value.trim()
        val parts = text.split('.')
        if (parts.size != 4) return null
        val nums = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            if (part.length > 1 && part.startsWith("0")) return null
            part.toInt().takeIf { it in 0..255 } ?: return null
        }
        val (a, b) = nums[0] to nums[1]
        val private = a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168)
        return if (private) text else null
    }
}
