package com.nanji.comfyworkbench.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max

/** 参考图上传前的处理结果：压缩过就是 JPEG，没压缩则沿用原文件。 */
data class UploadImage(
    val bytes: ByteArray,
    val extension: String,
    val mime: String,
    val compressed: Boolean,
)

/**
 * 参考图上传预处理（和网页端 `compressImage` 的规则保持一致）：
 *
 *  - 长边不超过 1280 且原图不超过 2MB：直接传原图（网页端也是这么省的）；
 *  - 否则用 BitmapFactory 先按 2 的幂采样解码（避免整图进内存），再缩到长边 1280；
 *  - EXIF 方向在解码后应用，竖拍照片不会横着上传；
 *  - 透明 PNG 铺白底再转 JPEG（直接把带 alpha 的位图压 JPEG 会变黑底）；
 *  - 解码/压缩失败时退回原始字节，尽量不打断上传流程；
 *  - 读取失败（打不开 uri / 空文件）抛出带原因的中文异常，由页面显示。
 *
 * 整个函数在 Dispatchers.IO 上执行，调用方在主线程直接 await 即可。
 */
suspend fun prepareImageForUpload(context: Context, uri: Uri): UploadImage = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val originalMime = safeImageMime(resolver.getType(uri))
    val original = runCatching {
        resolver.openInputStream(uri)?.use {
            HttpLimits.readLimited(it, HttpLimits.UPLOAD_MAX_BYTES, "参考图")
        }
    }.getOrElse { e ->
        throw IOException("读取图片失败：${e.message ?: "无法打开文件"}", e)
    } ?: throw IOException("读取图片失败：无法打开文件")
    if (original.isEmpty()) throw IOException("读取图片失败：文件是空的")
    prepareImageBytesInternal(original, originalMime)
}

/** 已生成作品转成参考图时使用同一套压缩规则（长边 ≤1280、透明底铺白、失败回退原图）。 */
suspend fun prepareImageBytesForUpload(bytes: ByteArray, filename: String): UploadImage = withContext(Dispatchers.IO) {
    if (bytes.isEmpty()) throw IOException("读取图片失败：文件是空的")
    prepareImageBytesInternal(bytes, safeImageMime(mimeOfFilename(filename, bytes)))
}

/** ContentResolver 返回的 MIME 是不可信字符串：只接受固定图片类型，避免 CR/LF 或奇怪类型进入请求头。 */
private fun safeImageMime(raw: String?): String {
    val mime = (raw.orEmpty()).trim().lowercase().substringBefore(';')
    return when (mime) {
        "image/png" -> "image/png"
        "image/jpeg", "image/jpg" -> "image/jpeg"
        "image/webp" -> "image/webp"
        "image/gif" -> "image/gif"
        "image/bmp", "image/x-ms-bmp" -> "image/bmp"
        else -> "image/jpeg"
    }
}

private fun mimeOfFilename(filename: String, bytes: ByteArray): String {
    val lower = filename.lowercase()
    return when {
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".webp") -> "image/webp"
        lower.endsWith(".gif") -> "image/gif"
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        else -> "image/png"
    }
}

private fun prepareImageBytesInternal(original: ByteArray, originalMime: String): UploadImage {
    fun originalImage(): UploadImage = UploadImage(
        bytes = original,
        extension = extensionOf(originalMime),
        mime = originalMime,
        compressed = false,
    )

    if (!originalMime.startsWith("image/") || originalMime == "image/gif") return originalImage()

    // 先读尺寸：只有 1x1 的 bounds 解码，不占大内存
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(original, 0, original.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return originalImage()

    val longest = max(bounds.outWidth, bounds.outHeight)
    val scale = if (longest > MAX_SIDE) MAX_SIDE.toFloat() / longest else 1f
    // 网页端：本来就不大且不超过 2MB 就原样上传
    if (scale >= 1f && original.size <= 2 * 1024 * 1024) return originalImage()

    val bitmap = runCatching { decodeSampled(original, bounds) }.getOrNull()
        ?: return originalImage()
    return runCatching { compress(bitmap, original, originalMime) }
        .getOrElse { originalImage() }
}

private const val MAX_SIDE = 1280
private const val JPEG_QUALITY = 92

/**
 * 采样解码：保证解码后的长边 >= 1280（再精确缩到 1280），
 * 同时不让 inSampleSize 大到把细节提前丢掉。
 */
private fun decodeSampled(bytes: ByteArray, bounds: BitmapFactory.Options): Bitmap {
    val longest = max(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / (sample * 2) >= MAX_SIDE) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: error("图片解码失败")
}

private fun compress(
    decoded: Bitmap,
    original: ByteArray,
    originalMime: String,
): UploadImage {
    // EXIF 方向：平台 ExifInterface 可直接吃 ByteArrayInputStream（API 24+）
    val orientation = runCatching {
        ExifInterface(ByteArrayInputStream(original)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(270f)
                postScale(-1f, 1f)
            }
        }
    }
    val oriented = if (orientation == ExifInterface.ORIENTATION_NORMAL) {
        decoded
    } else {
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }

    val longSide = max(oriented.width, oriented.height)
    val targetScale = if (longSide > MAX_SIDE) MAX_SIDE.toFloat() / longSide else 1f
    val width = (oriented.width * targetScale).toInt().coerceAtLeast(1)
    val height = (oriented.height * targetScale).toInt().coerceAtLeast(1)
    val scaled = if (width == oriented.width && height == oriented.height) {
        oriented
    } else {
        Bitmap.createScaledBitmap(oriented, width, height, true)
    }

    // 透明 PNG（以及带 alpha 的 WebP）：铺白底再压 JPEG，避免 alpha 变成黑底
    val hasAlpha = scaled.hasAlpha()
    val canvasBitmap = if (hasAlpha) {
        Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888).also { out ->
            Canvas(out).apply {
                drawColor(Color.WHITE)
                drawBitmap(scaled, 0f, 0f, null)
            }
        }
    } else {
        scaled
    }

    val output = ByteArrayOutputStream()
    val ok = canvasBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
    if (!ok) error("图片压缩失败")
    return UploadImage(
        bytes = output.toByteArray(),
        extension = "jpg",
        mime = "image/jpeg",
        compressed = true,
    )
}

private fun extensionOf(mime: String): String = when {
    mime.contains("png") -> "png"
    mime.contains("webp") -> "webp"
    mime.contains("gif") -> "gif"
    mime.contains("heic") || mime.contains("heif") -> "heic"
    else -> "jpg"
}
