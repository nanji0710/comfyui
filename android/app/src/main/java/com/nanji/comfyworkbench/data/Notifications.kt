package com.nanji.comfyworkbench.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nanji.comfyworkbench.MainActivity
import com.nanji.comfyworkbench.R

/**
 * 本地通知（0.10.0）：生成完成 / 失败时提醒一下。
 *
 * 刻意不用前台服务：任务本身在 ComfyUI 电脑端跑，App 只是在轮询；
 * 这里只发一条普通通知，点开回到 App（singleTop，不会新建第二个实例）。
 * Android 13+ 的通知权限被拒绝时全部静默降级，不影响生成和页面使用。
 */
object Notifications {

    private const val CHANNEL_ID = "generation"
    private const val CHANNEL_NAME = "生成结果"
    private const val CHANNEL_DESC = "工作流生成完成或失败时提醒"

    /** 页面轮询与灵动岛前台服务可能同时看到任务结束，按 runId+status 只提醒一次。 */
    private val finishedNotified = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            if (!super.add(element)) return false
            while (size > 32) remove(first())
            return true
        }
    }

    /** Android 13+ 需要用户授权通知；更低版本默认允许。 */
    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)
    }

    /** 幂等：重复调用只会更新已有 Channel。 */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = CHANNEL_DESC
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * 发一条生成结果通知。
     *
     * @param status done / partial / error / cancelled
     * @param error 失败摘要（error/partial 时用，截断到 80 字，避免通知被撑爆）
     */
    @SuppressLint("MissingPermission")
    fun notifyRunFinished(
        context: Context,
        templateName: String,
        runId: String,
        status: String,
        imageCount: Int,
        elapsedMs: Long,
        error: String? = null,
    ) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val dedupeKey = if (runId.isBlank()) "" else "$runId|$status"
        if (dedupeKey.isNotBlank()) {
            val first = synchronized(finishedNotified) { finishedNotified.add(dedupeKey) }
            if (!first) return
        }

        val name = templateName.ifBlank { "工作流" }
        val title = when (status) {
            "done" -> "$name 生成完成"
            "partial" -> "$name 部分完成"
            "error" -> "$name 生成失败"
            "cancelled" -> "$name 已取消"
            else -> return
        }
        val seconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        val cost = when {
            seconds < 60 -> "${seconds} 秒"
            else -> "${seconds / 60} 分 ${seconds % 60} 秒"
        }
        val body = when (status) {
            "done" -> "$imageCount 张 · 耗时 $cost"
            "cancelled" -> "已取消 · 耗时 $cost"
            "partial" -> {
                val reason = error?.trim()?.take(80).orEmpty().ifBlank { "部分图片生成失败" }
                "已出 $imageCount 张 · $reason · 耗时 $cost"
            }
            else -> {
                val reason = error?.trim()?.take(80).orEmpty().ifBlank { "生成过程中出错" }
                "$reason · 耗时 $cost"
            }
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            // singleTop + CLEAR_TOP：已经开着就回到原来的页面，不重建第二个 Activity
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("run_id", runId)
        }
        val pending = PendingIntent.getActivity(
            context,
            runId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setWhen(System.currentTimeMillis())
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(runId.hashCode(), notification)
        }
    }
}
