package com.nanji.comfyworkbench.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** 读取服务端响应时的硬上限，防止恶意/异常服务器把整台手机内存读爆。 */
object HttpLimits {
    const val JSON_MAX_BYTES = 4 * 1024 * 1024
    const val TEXT_MAX_BYTES = 64 * 1024
    const val IMAGE_MAX_BYTES = 128 * 1024 * 1024
    const val UPLOAD_MAX_BYTES = 32 * 1024 * 1024

    fun readLimited(stream: InputStream, maxBytes: Int, what: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw ApiException("$what 超出大小上限（${maxBytes / 1024 / 1024} MB）")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    fun readText(stream: InputStream, maxBytes: Int, what: String): String =
        String(readLimited(stream, maxBytes, what), StandardCharsets.UTF_8)
}
