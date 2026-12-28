package com.nanji.comfyworkbench.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.RequiresApi
import com.nanji.comfyworkbench.MainActivity
import com.nanji.comfyworkbench.R
import org.json.JSONObject
import java.util.Locale

/**
 * 生成进度「灵动岛」发布器。
 *
 * Android 没有跨厂商统一的灵动岛 API，所以这里按系统/厂商分别投递：
 * - Android 16+：标准 Live Updates（ProgressStyle + requestPromotedOngoing + 短状态文案），
 *   Pixel、ColorOS 16+、HyperOS 3+ 等把提升后的常驻通知显示为状态栏/锁屏胶囊；
 * - 小米 HyperOS：`miui.focus.param` 焦点通知 / 超级岛参数；
 * - OPPO ColorOS：`IntelligentIntent` 内容提供者「流体云」任务胶囊；
 * - vivo OriginOS：`notification.superx.*` 原子岛协议；
 * - 荣耀 MagicOS 10+ / Android 17：使用标准 Live Updates，由系统渲染为灵动胶囊（不使用荣耀私有 CapsuleData）。
 *
 * 这些厂商协议由系统自行决定是否采纳/渲染；没有对应权限或系统不支持时不会崩溃，
 * 也不会额外发一条普通完成通知（完成通知仍由 [Notifications.notifyRunFinished] 负责）。
 */
object GenerationIsland {

    private const val TAG = "GenerationIsland"
    /** v2：替换早期 IMPORTANCE_DEFAULT 渠道，避免系统把旧渠道当作普通通知。 */
    const val CHANNEL_ID = "generation_island_v2"
    /** 固定 ID：岛是一个位置，不是通知列表里的一条。 */
    const val NOTIFICATION_ID = 0x15A1

    private const val EXTRA_REQUEST_PROMOTED = "android.requestPromotedOngoing"
    private const val XIAOMI_FOCUS_PARAM = "miui.focus.param"
    private const val XIAOMI_FOCUS_PICS = "miui.focus.pics"
    private const val XIAOMI_PIC_KEY = "miui.focus.pic_imageText"

    private const val VIVO_SCENE = "TRAIN"
    private const val OPPO_AUTHORITY = "IntelligentIntent"
    private const val OPPO_METHOD = "shareIntent"
    private const val OPPO_TASK_ID = "comfyworkbench-generation"

    @Volatile
    private var vivoSceneRegistered = false
    @Volatile
    private var oppoActive = false

    data class State(
        val runId: String = "",
        val title: String = "像素光束",
        val detail: String = "正在同步生成进度",
        val shortText: String = "生成中",
        val progress: Int = 0,
        val indeterminate: Boolean = true,
        val activeCount: Int = 1,
        val remaining: Int = 0,
        val total: Int = 0,
        val elapsedSec: Long = 0,
        val executing: Boolean = false,
    )

    /** 只在手机确实有灵动岛/实时更新能力时才启动前台服务，避免变成普通常驻通知。 */
    fun isSupported(context: Context): Boolean {
        val promoted = canPostPromoted(context)
        val supported = when {
            isXiaomi() -> promoted || xiaomiFocusAllowed(context)
            isOppo() -> promoted || oppoProviderAvailable(context)
            isVivo() -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
            // 荣耀 MagicOS 10 的第三方灵动胶囊走 Android 16 实时通知（按应用单独开启）。
            isHonor() -> promoted
            else -> promoted
        }
        Log.d(
            TAG,
            "island capability brand=${Build.BRAND}/${Build.MANUFACTURER} sdk=${Build.VERSION.SDK_INT} promoted=$promoted supported=$supported",
        )
        return supported
    }

    /** Android 16+ 未开启本应用的「实时通知 / 灵动胶囊」开关：需要引导用户去系统设置打开。 */
    fun requiresPromotionSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        if (canPostPromoted(context)) return false
        if (isXiaomi() && xiaomiFocusAllowed(context)) return false
        if (isOppo() && oppoProviderAvailable(context)) return false
        if (isVivo()) return false
        return true
    }

    /** 打开系统里本应用的「实时通知 / 灵动胶囊」开关页（各厂商入口不同，按顺序兜底）。 */
    fun openPromotionSettings(context: Context) {
        val pkg = context.packageName
        val intents = buildList {
            add(
                Intent("android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS")
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg),
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                add(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg),
                )
            }
            add(
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg),
            )
            add(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        }
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (_: Throwable) {
                // 换下一个入口
            }
        }
    }

    private fun canPostPromoted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        return runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.canPostPromotedNotifications() == true
        }.getOrDefault(false)
    }

    private fun xiaomiFocusAllowed(context: Context): Boolean {
        val protocol = runCatching {
            android.provider.Settings.System.getInt(
                context.contentResolver,
                "notification_focus_protocol",
                0,
            )
        }.getOrDefault(0)
        if (protocol < 1) return false
        return runCatching {
            val extras = Bundle().apply { putString("package", context.packageName) }
            context.contentResolver.call(
                Uri.parse("content://miui.statusbar.notification.public"),
                "canShowFocus",
                null,
                extras,
            )?.getBoolean("canShowFocus", false) == true
        }.getOrDefault(false)
    }

    private fun oppoProviderAvailable(context: Context): Boolean {
        val client = runCatching {
            context.contentResolver.acquireUnstableContentProviderClient(OPPO_AUTHORITY)
        }.getOrNull() ?: return false
        client.close()
        return true
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "生成进度",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "在灵动岛/状态栏显示图片生成进度"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun publish(context: Context, state: State) {
        val app = context.applicationContext
        ensureChannel(app)
        if (isVivo()) {
            if (!vivoSceneRegistered) {
                vivoSceneRegistered = true
                registerVivoScene(app)
            }
        }
        val notification = buildNotification(app, state)
        try {
            val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, notification)
        } catch (t: Throwable) {
            Log.w(TAG, "notify failed: ${t.javaClass.simpleName}")
        }
        if (isOppo()) {
            try {
                val action = if (oppoActive) 1 else 0
                if (pushOppo(app, action, state)) oppoActive = true
            } catch (t: Throwable) {
                Log.w(TAG, "oppo fluid cloud failed: ${t.javaClass.simpleName}")
            }
        }
    }

    fun finish(context: Context) {
        val app = context.applicationContext
        if (isVivo()) {
            runCatching {
                val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildVivoEndNotification(app))
                manager.cancel(NOTIFICATION_ID)
            }
        } else {
            runCatching {
                val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.cancel(NOTIFICATION_ID)
            }
        }
        if (isOppo() && oppoActive) {
            oppoActive = false
            runCatching { pushOppoFinish(app) }
        }
    }

    fun buildNotification(context: Context, state: State): Notification {
        val launch = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (state.runId.isNotBlank()) putExtra("run_id", state.runId)
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val progress = state.progress.coerceIn(0, 100)
        val shortText = state.shortText.trim().ifBlank { "生成中" }.take(12)

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.title)
            .setContentText(state.detail)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setColor(0xFF0A7CFF.toInt())
            .addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED, true) })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            applyLiveUpdates(builder, progress, state.indeterminate, shortText)
        } else {
            builder.setStyle(Notification.BigTextStyle().bigText(state.detail))
                .setProgress(100, progress, state.indeterminate)
        }

        when {
            isXiaomi() -> attachXiaomi(context, builder, state, shortText)
            isVivo() -> attachVivo(context, builder, state, progress, shortText)
        }

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // 官方要求实时通知不得 setColorized(true)；Android 16.0 早期版本 hasPromotableCharacteristics
            // 仍有要求彩色化的旧实现，只有这种旧系统（且非荣耀）才回退到彩色形状。
            builder.setColorized(false)
            var built = builder.build()
            val legacy36 = Build.VERSION.SDK_INT == Build.VERSION_CODES.BAKLAVA &&
                Build.VERSION.SDK_INT_FULL < 3600001
            if (legacy36 && !isHonor() && !built.hasPromotableCharacteristics()) {
                builder.setColorized(true)
                built = builder.build()
            }
            built
        } else {
            builder.build()
        }
        return notification
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun applyLiveUpdates(
        builder: Notification.Builder,
        progress: Int,
        indeterminate: Boolean,
        shortText: String,
    ) {
        // 系统/厂商渲染进度条时只接受 ProgressStyle 的分段与颜色；用多段蓝紫渐变并随时间平移，
        // 形成类似「波浪起伏」的流动色带，而不是单色一条来回闪。
        val phase = ((System.currentTimeMillis() / 1000L) % WAVE_COLORS.size).toInt()
        val style = Notification.ProgressStyle()
        repeat(20) { index ->
            val color = WAVE_COLORS[(index + phase) % WAVE_COLORS.size]
            style.addProgressSegment(Notification.ProgressStyle.Segment(5).setColor(color))
        }
        if (indeterminate) {
            // 不确定进度：系统负责滚动动画，用固定波浪色带显示所有分段。
            style.setStyledByProgress(false).setProgressIndeterminate(true)
        } else {
            style.setProgress(progress)
                .setProgressIndeterminate(false)
                .setStyledByProgress(true)
        }
        builder.setStyle(style)
        builder.setShortCriticalText(shortText)
        builder.addExtras(Bundle().apply { putString("android.shortCriticalText", shortText) })
        // Android 16.1+/17 是公开 Builder 方法；16.0 无此方法时上面的 EXTRA 同样有效。
        runCatching {
            Notification.Builder::class.java
                .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                .invoke(builder, true)
        }
    }

    /** 蓝→靛→紫的柔和波浪色带（循环使用）。 */
    private val WAVE_COLORS = intArrayOf(
        0xFF56CCF2.toInt(),
        0xFF4A9DFF.toInt(),
        0xFF5B6CFF.toInt(),
        0xFF8B6CFF.toInt(),
        0xFF5B6CFF.toInt(),
        0xFF4A9DFF.toInt(),
    )

    private fun isXiaomi(): Boolean {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase(Locale.ROOT)
        return brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")
    }

    private fun isOppo(): Boolean {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase(Locale.ROOT)
        return brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme")
    }

    private fun isVivo(): Boolean {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase(Locale.ROOT)
        return brand.contains("vivo") || brand.contains("iqoo")
    }

    private fun isHonor(): Boolean {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase(Locale.ROOT)
        return brand.contains("honor")
    }

    // ---------------------------------------------------------------------
    // 小米 HyperOS 焦点通知 / 超级岛
    // ---------------------------------------------------------------------

    private fun attachXiaomi(
        context: Context,
        builder: Notification.Builder,
        state: State,
        shortText: String,
    ) {
        runCatching {
            // 部分系统读取 Settings.System 的协议版本；读不到说明不支持焦点通知。
            val protocol = runCatching {
                android.provider.Settings.System.getInt(
                    context.contentResolver,
                    "notification_focus_protocol",
                    0,
                )
            }.getOrDefault(0)
            if (protocol <= 0) return@runCatching
            val picInfo = JSONObject()
                .put("type", 1)
                .put("pic", XIAOMI_PIC_KEY)
            val leftText = JSONObject()
                .put("frontTitle", "像素光束")
                .put("title", shortText)
                .put("content", state.title)
                .put("useHighLight", true)
            val bigIsland = JSONObject()
                .put(
                    "imageTextInfoLeft",
                    JSONObject()
                        .put("type", 1)
                        .put("picInfo", picInfo)
                        .put("textInfo", leftText),
                )
                .put("textInfo", JSONObject().put("title", state.detail))
            val paramIsland = JSONObject()
                .put("islandProperty", 1)
                .put("islandOrder", true)
                .put("islandTimeout", 3600)
                .put("bigIslandArea", bigIsland)
                .put("smallIslandArea", JSONObject().put("picInfo", picInfo))
            val paramV2 = JSONObject()
                .put("protocol", protocol.coerceIn(1, 3))
                .put("business", "comfyworkbench")
                .put("enableFloat", false)
                .put("updatable", true)
                .put("filterWhenNoPermission", false)
                .put("ticker", "$shortText · ${state.title}")
                .put("tickerPic", XIAOMI_PIC_KEY)
                .put("aodTitle", shortText)
                .put("aodPic", XIAOMI_PIC_KEY)
                .put("islandFirstFloat", false)
                .put("param_island", paramIsland)
            val json = JSONObject().put("param_v2", paramV2).toString()
            val icon = Icon.createWithResource(context, R.drawable.ic_notification)
            if (json.toByteArray(Charsets.UTF_8).size > 3072) return@runCatching
            builder.addExtras(
                Bundle().apply {
                    putString(XIAOMI_FOCUS_PARAM, json)
                    putBundle(
                        XIAOMI_FOCUS_PICS,
                        Bundle().apply { putParcelable(XIAOMI_PIC_KEY, icon) },
                    )
                },
            )
        }.onFailure { Log.w(TAG, "xiaomi extras failed: ${it.javaClass.simpleName}") }
    }

    // ---------------------------------------------------------------------
    // vivo OriginOS 原子岛
    // ---------------------------------------------------------------------

    private fun attachVivo(
        context: Context,
        builder: Notification.Builder,
        state: State,
        progress: Int,
        shortText: String,
    ) {
        runCatching {
            builder.addExtras(buildVivoExtras(context, state, progress, shortText))
        }.onFailure { Log.w(TAG, "vivo extras failed: ${it.javaClass.simpleName}") }
    }

    private fun buildVivoExtras(
        context: Context,
        state: State,
        progress: Int,
        shortText: String,
    ): Bundle {
        val icon = Icon.createWithResource(context, R.drawable.ic_notification)
        val accent = 0xFF0A7CFF.toInt()
        val out = Bundle()
        out.putInt("notification.superx.operation", 0)
        out.putBoolean("notification.superx.showNotify", true)
        out.putInt("notification.superx.template", 2)
        out.putString("notification.superx.scene", VIVO_SCENE)
        out.putInt("notification.superx.changedRecord", 0)

        out.putBundle(
            "notification.superx.baseInfos",
            Bundle().apply {
                putCharSequence("notification.superx.baseInfos.title", state.title)
                putCharSequence("notification.superx.baseInfos.content", state.detail)
                putParcelable("notification.superx.baseInfos.icon", icon)
                if (shortText.isNotBlank()) {
                    putInt("notification.superx.baseInfos.subInfo", 1)
                    putString("notification.superx.baseInfos.subText", shortText)
                }
            },
        )
        out.putBundle(
            "notification.superx.capsule",
            Bundle().apply {
                putInt("notification.superx.capsule.state", 1)
                putCharSequence("notification.superx.capsule.content", shortText)
                putParcelable("notification.superx.capsule.icon", icon)
            },
        )
        out.putBundle(
            "notification.superx.infos",
            Bundle().apply {
                putInt("notification.superx.infos.progress", progress.coerceIn(0, 100))
                putInt("notification.superx.infos.progressColor", accent)
                putParcelableArrayList("notification.superx.infos.nodeIcon", arrayListOf(icon, icon))
                putParcelable("notification.superx.infos.indicatorIcon", icon)
                putInt("notification.superx.infos.indicatorLoc", 1)
            },
        )
        out.putBundle(
            "notification.superx.shortInfos",
            Bundle().apply {
                putString("notification.superx.shortInfos.describeShort", state.title)
                putString("notification.superx.shortInfos.coreInfoShort", state.detail)
                putParcelable("notification.superx.shortInfos.image", icon)
            },
        )
        out.putBundle(
            "notification.superx.island",
            Bundle().apply {
                putInt("island.superx.leftTemplate", 1)
                putInt("island.superx.rightTemplate", 2)
                putBundle(
                    "island.superx.leftInfo",
                    Bundle().apply {
                        putString("island.superx.leftInfo.content", shortText)
                        putParcelable("island.superx.leftInfo.icon", icon)
                    },
                )
                putBundle(
                    "island.superx.rightInfo",
                    Bundle().apply {
                        putInt("island.superx.rightInfo.progressValue", progress.coerceIn(0, 100))
                        putInt("island.superx.rightInfo.progressState", 0)
                        putInt("island.superx.rightInfo.progressColor", accent)
                    },
                )
            },
        )
        return out
    }

    private fun buildVivoEndNotification(context: Context): Notification {
        ensureChannel(context)
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
        builder.addExtras(
            Bundle().apply {
                putInt("notification.superx.operation", 2)
                putBoolean("notification.superx.showNotify", false)
            },
        )
        return builder.build()
    }

    private fun registerVivoScene(context: Context) {
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE)
            val method = NotificationManager::class.java.getMethod(
                "setSuperXInfosSceneList",
                MutableList::class.java,
                MutableList::class.java,
                MutableList::class.java,
                MutableList::class.java,
            )
            method.invoke(
                manager,
                arrayListOf(VIVO_SCENE),
                arrayListOf("true"),
                arrayListOf(context.packageName),
                arrayListOf("true"),
            )
        }
    }

    // ---------------------------------------------------------------------
    // OPPO ColorOS 流体云
    // ---------------------------------------------------------------------

    private fun pushOppo(context: Context, action: Int, state: State): Boolean {
        val progress = state.progress.coerceIn(0, 100)
        val title = state.title.take(60)
        val content = state.detail.take(80)
        val json = JSONObject().apply {
            put("intentName", "ComfyWorkbench.Generation")
            put("identifier", OPPO_TASK_ID)
            put("timestamp", System.currentTimeMillis())
            put("intentAction", JSONObject().put("actionStatus", action))
            put(
                "intentEntity",
                JSONObject().apply {
                    put("entityName", "TASK")
                    put("entityId", OPPO_TASK_ID)
                    if (action != 2) {
                        put("milestone", JSONObject().put("code", 10).put("text", "running"))
                        put(
                            "capsule",
                            JSONObject().put("leftText", title).put("rightText", state.shortText),
                        )
                        put(
                            "primary",
                            JSONObject()
                                .put("title", title)
                                .put("content", content)
                                .put("clickAction", "comfyworkbench://task"),
                        )
                        put(
                            "secondaryData",
                            JSONObject()
                                .put("type", "PROGRESS")
                                .put("progress", progress)
                                .put("style", "inside")
                                .put("nodeLabels", arrayOf("开始", "生成中", "完成")),
                        )
                    }
                },
            )
        }.toString()
        val client = context.contentResolver.acquireUnstableContentProviderClient(OPPO_AUTHORITY)
            ?: return false
        try {
            val result = client.call(
                OPPO_METHOD,
                null,
                Bundle().apply { putString("intentData", json) },
            )
            return result != null
        } finally {
            client.close()
        }
    }

    private fun pushOppoFinish(context: Context) {
        val json = JSONObject().apply {
            put("intentName", "ComfyWorkbench.Generation")
            put("identifier", OPPO_TASK_ID)
            put("timestamp", System.currentTimeMillis())
            put("intentAction", JSONObject().put("actionStatus", 2))
            put(
                "intentEntity",
                JSONObject().apply {
                    put("entityName", "TASK")
                    put("entityId", OPPO_TASK_ID)
                },
            )
        }.toString()
        val client = context.contentResolver.acquireUnstableContentProviderClient(OPPO_AUTHORITY) ?: return
        try {
            client.call(OPPO_METHOD, null, Bundle().apply { putString("intentData", json) })
        } finally {
            client.close()
        }
    }
}
