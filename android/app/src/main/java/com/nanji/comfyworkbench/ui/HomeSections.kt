package com.nanji.comfyworkbench.ui
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.key
import androidx.compose.foundation.gestures.detectDragGestures
import com.nanji.comfyworkbench.R
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.Me
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

internal fun greetingText(): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when {
        hour < 6 -> "夜深了"
        hour < 12 -> "上午好"
        hour < 18 -> "下午好"
        else -> "晚上好"
    }
}

/** 顶部状态胶囊（对齐 V3 HTML）：工作站正常/离线 + 模板数 + 今日剩余，点击打开状态操作面板。 */
@Composable
internal fun ServiceCard(
    isAdmin: Boolean,
    accountIsAdmin: Boolean,
    remaining: Int?,
    templateCount: Int,
    healthy: Boolean,
    loading: Boolean,
    lanHint: String?,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
) {
    val admin = isAdmin || accountIsAdmin
    val dotColor = when {
        !healthy -> WbColors.Danger
        loading && templateCount == 0 -> WbColors.InkFaint
        else -> WbColors.Ok
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 2.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(50))
                    .background(WbColors.Surface)
                    .border(1.dp, WbColors.Line, RoundedCornerShape(50))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(11.dp)
                        .background(dotColor.copy(alpha = 0.18f), CircleShape)
                        .padding(2.dp)
                        .background(dotColor, CircleShape),
                )
                Text(
                    if (!healthy) "工作站离线" else if (loading && templateCount == 0) "正在检查…" else "工作站正常",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = if (!healthy) WbColors.DangerInk else WbColors.Ink,
                    maxLines = 1,
                )
                Box(Modifier.width(1.dp).height(11.dp).background(WbColors.LineStrong))
                Text(
                    "$templateCount 个模板",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                    maxLines = 1,
                )
                Box(Modifier.width(1.dp).height(11.dp).background(WbColors.LineStrong))
                Text(
                    remaining?.let { "剩 $it 张" } ?: "不限张数",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                WbIconView(WbIcon.ChevronRight, Modifier.size(13.dp), tint = WbColors.InkFaint)
            }
            IosPill(
                if (admin) "管理员" else "普通账号",
                if (admin) WbColors.BlueInk else WbColors.InkSoft,
                if (admin) WbColors.BlueSoft else WbColors.Fill,
            )
            Box(
                Modifier
                    .size(44.dp)
                    .wbLiquidGlass(CircleShape, elevation = 6.dp, strong = true)
                    .clickable(enabled = !loading, interactionSource = null, indication = null, role = Role.Button, onClick = onRefresh),
                contentAlignment = Alignment.Center,
            ) {
                if (loading) {
                    androidx.compose.material3.CircularProgressIndicator(
                        Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = WbColors.Blue,
                    )
                } else {
                    WbIconView(WbIcon.Refresh, Modifier.size(16.dp), tint = WbColors.BlueDeep)
                }
            }
        }
        if (lanHint != null) {
            Text(
                lanHint,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.Warn,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp, top = 4.dp),
            )
        }
    }
}

/** 首页「开始创作」推荐卡与实况任务共用同一套主视觉：深蓝渐变、柔和光晕、白色玻璃胶囊。 */
@Composable
private fun HeroCardSurface(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier
            .clip(shape)
            .background(
                // V3 暗房主视觉：近黑蓝底 + 克制电光蓝辉光，不再使用高饱和亮蓝渐变。
                Brush.linearGradient(
                    0f to Color(0xFF102033),
                    0.58f to Color(0xFF0B0D12),
                    1f to Color(0xFF08090C),
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.05f)),
                ),
                shape = shape,
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                }
            ),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(WbColors.Blue.copy(alpha = 0.18f), Color.Transparent),
                    center = Offset(w * 0.86f, h * 0.06f),
                    radius = w * 0.58f,
                ),
                radius = w * 0.58f,
                center = Offset(w * 0.86f, h * 0.06f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF2F5BFF).copy(alpha = 0.12f), Color.Transparent),
                    center = Offset(w * 0.34f, h * 1.12f),
                    radius = w * 0.62f,
                ),
                radius = w * 0.62f,
                center = Offset(w * 0.34f, h * 1.12f),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 13.dp),
            content = content,
        )
    }
}

@Composable
private fun HeroChip(
    text: String,
    icon: WbIcon? = null,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) {
            WbIconView(icon, Modifier.size(11.dp), tint = Color.White)
        }
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
        )
    }
}

@Composable
internal fun LiveTaskCard(
    run: QueueRun,
    elapsedSeconds: Long,
    pageLabel: String? = null,
    onOpenTasks: () -> Unit,
    onCancel: () -> Unit,
) {
    // 是否真的在等显卡由 QueueRun.displayStatus 判定：running 有进度/已出图/收尾都不再算排队。
    val waiting = run.displayStatus == "queued"
    val generating = run.isActive && !waiting
    val progressKnown = generating && run.progress in 0..100
    val finishing = generating && run.isFinishing
    val statusLine = when {
        waiting && run.status == "queued" -> "准备提交到队列…"
        waiting -> "排队中，等待前序任务完成…"
        finishing -> "正在保存生成结果…"
        else -> "正在生成…"
    }
    HeroCardSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.18f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .background(if (generating) Color(0xFF8FF2BA) else Color(0xFFFFD27A), CircleShape),
                )
                Text(
                    if (waiting) "实况 · 排队中" else "实况 · 正在生成",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                buildString {
                    if (pageLabel != null) append(pageLabel).append(" · ")
                    append(formatElapsed(elapsedSeconds))
                },
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = Color.White.copy(alpha = 0.82f),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (generating) {
                    WbIconView(WbIcon.Sparkles, Modifier.size(20.dp), tint = Color.White, filled = true)
                } else {
                    WbIconView(WbIcon.Clock, Modifier.size(20.dp), tint = Color.White)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (finishing) "${run.templateName.ifBlank { "未命名工作流" }} · 即将完成"
                    else run.templateName.ifBlank { "未命名工作流" },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 17.sp,
                        lineHeight = 21.sp,
                        letterSpacing = (-0.2).sp,
                    ),
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "$statusLine · 共 ${run.totalCount} 张",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = Color.White.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (progressKnown) {
                Text(
                    "${run.progress}%",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                )
            } else {
                androidx.compose.material3.CircularProgressIndicator(
                    Modifier.size(20.dp),
                    strokeWidth = 2.2.dp,
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.27f),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        LiveProgressBar(if (progressKnown) run.progress else null)
        Spacer(Modifier.height(9.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HeroChip("剩余 ${run.remainingCount} 张")
                HeroChip("共 ${run.totalCount} 张")
            }
            Spacer(Modifier.width(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.18f))
                        .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onCancel)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "取消",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
                Box(
                    Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White)
                        .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpenTasks)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "查看进度",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF0A5FCC),
                    )
                }
            }
        }
    }
}

/** 实况卡片进度条：有真实百分比就显示填充进度，暂未拿到进度时用循环高亮段表示进行中。 */
@Composable
internal fun LiveProgressBar(progress: Int?) {
    if (progress != null) {
        val fraction by animateFloatAsState(
            targetValue = progress.coerceIn(0, 100) / 100f,
            label = "live-progress-value",
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.22f)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF9BE7FF), Color.White, Color(0xFFD4C8FF)),
                        ),
                    ),
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "live-progress")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "live-progress-phase",
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(4) { index ->
            val raw = kotlin.math.abs(phase - (index + 0.5f))
            val dist = minOf(raw, 4f - raw).coerceIn(0f, 1f)
            val alpha = 0.22f + 0.78f * (1f - dist)
            Box(
                Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = alpha)),
            )
        }
    }
}

internal fun formatElapsed(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

internal data class TemplateLook(
    val tag: String,
    val headline: String,
    val desc: String,
    val icon: WbIcon,
    val tint: Color,
    val bg: Color,
)

/** 卡片文案只按服务端模板能力（是否有参考图/提示词）生成，不按具体工作流名称特调。 */
internal fun lookOf(tpl: TemplateInfo): TemplateLook {
    return when {
        tpl.hasImage && tpl.hasText -> TemplateLook(
            tag = "参考图编辑",
            headline = "上传参考图，\n按描述修改",
            desc = "参考图编辑 · 保持主体",
            icon = WbIcon.Image,
            tint = WbColors.BlueInk,
            bg = WbColors.BlueSoft,
        )
        tpl.hasImage -> TemplateLook(
            tag = "图片处理",
            headline = "上传图片，\n直接生成",
            desc = "图片处理 · 按模板处理",
            icon = WbIcon.Image,
            tint = WbColors.BlueInk,
            bg = WbColors.BlueSoft,
        )
        tpl.hasText -> TemplateLook(
            tag = "文生图",
            headline = "把一句话\n变成一幅画",
            desc = "文生图 · 提示词创作",
            icon = WbIcon.Sparkles,
            tint = WbColors.BlueDeep,
            bg = WbColors.BlueSoft,
        )
        else -> TemplateLook(
            tag = "工作流",
            headline = "开始一次\n新的创作",
            desc = "按模板参数生成",
            icon = WbIcon.Sparkles,
            tint = WbColors.BlueDeep,
            bg = WbColors.BlueSoft,
        )
    }
}

/** 卡片副标题只按服务端模板能力生成，不绑定具体工作流名称。 */
private fun templateMeta(tpl: TemplateInfo): String {
    val caps = buildList {
        if (tpl.hasText) add("提示词")
        if (tpl.hasImage) add("参考图")
    }
    return buildString {
        append("${tpl.paramCount} 个参数")
        if (caps.isNotEmpty()) append(" · ").append(caps.joinToString(" · "))
    }
}

/** 没有生成记录时的本地占位封面：按模板 id 稳定分配，首页模板卡与继续上次共用。 */
internal fun templateFallbackCover(tplId: String): Int {
    val covers = intArrayOf(
        R.drawable.v3_tpl_1, R.drawable.v3_tpl_2, R.drawable.v3_tpl_3,
        R.drawable.v3_tpl_4, R.drawable.v3_tpl_5, R.drawable.v3_tpl_6,
    )
    return covers[Math.abs(tplId.hashCode()) % covers.size]
}

@Composable
internal fun FeaturedTemplateCard(
    tpl: TemplateInfo,
    api: WorkbenchApi,
    cover: ImageRef?,
    onClick: () -> Unit,
) {
    val look = lookOf(tpl)
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp)
            .clip(shape)
            .background(Color(0xFF0B0D11))
            .border(1.dp, WbColors.Line, shape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        if (cover != null) {
            // 优先使用该工作流最近一次生成的作品作为封面
            AuthedImage(
                api = api,
                image = cover,
                width = 720,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Image(
                painter = painterResource(R.drawable.v3_home_hero),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x33000000),
                        0.45f to Color(0x99090B10),
                        1f to Color(0xF208090C),
                    )
                ),
        )
        Column(
            Modifier
                .matchParentSize()
                .padding(horizontal = 15.dp, vertical = 13.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.18f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    WbIconView(WbIcon.Sparkles, Modifier.size(12.dp), tint = Color.White, filled = true)
                    Text(
                        "推荐工作流",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(32.dp)
                        .background(Color.White.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    WbIconView(WbIcon.ChevronRight, Modifier.size(17.dp), tint = Color.White)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                tpl.name,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 20.sp,
                    lineHeight = 25.sp,
                    letterSpacing = (-0.3).sp,
                ),
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                look.tag,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = Color.White.copy(alpha = 0.84f),
                maxLines = 1,
            )
            Spacer(Modifier.height(11.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HeroChip("${tpl.paramCount} 个参数")
                if (tpl.hasText) HeroChip("提示词", WbIcon.Edit)
                if (tpl.hasImage) HeroChip("参考图", WbIcon.Image)
            }
        }
    }
}

@Composable
internal fun TemplateCard(
    tpl: TemplateInfo,
    api: WorkbenchApi,
    cover: ImageRef?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    // V3 暗房模板卡：优先使用该工作流最近作品封面，没有生成记录时退回本地摄影占位。
    val look = lookOf(tpl)
    val shape = RoundedCornerShape(18.dp)
    val fallbackCover = remember(tpl.id) { templateFallbackCover(tpl.id) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(WbColors.Surface)
            .border(1.dp, WbColors.Line, shape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(122.dp)
                .background(WbColors.Surface2),
        ) {
            if (cover != null) {
                AuthedImage(
                    api = api,
                    image = cover,
                    width = 320,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Image(
                    painter = painterResource(fallbackCover),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                tpl.name,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp),
                fontWeight = FontWeight.ExtraBold,
                color = WbColors.Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "${look.tag} · ${templateMeta(tpl)}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = WbColors.InkSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ToolBarButton(
    icon: WbIcon,
    iconTint: Color,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val highlight = rememberInteractiveHighlight(intensity = 0.7f)
    val shape = RoundedCornerShape(17.dp)
    Column(
        modifier
            .height(66.dp)
            .wbPressScale(highlight, grow = true, amount = 0.05f)
            .clip(shape)
            .background(WbColors.Surface)
            .border(1.dp, WbColors.Line, shape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(horizontal = 13.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        WbIconView(icon, Modifier.size(20.dp), tint = iconTint)
        Spacer(Modifier.height(5.dp))
        Text(
            title,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp, lineHeight = 16.sp),
            fontWeight = FontWeight.Bold,
            color = WbColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RecentTile(
    api: WorkbenchApi,
    image: ImageRef,
    run: GalleryRun,
    isFavorite: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .width(92.dp)
            .height(92.dp)
            .clip(shape)
            .background(WbColors.Surface3)
            .border(1.dp, WbColors.Line, shape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        AuthedImage(
            api = api,
            image = image,
            width = 240,
            contentDescription = run.templateName.ifBlank { image.filename },
            modifier = Modifier.matchParentSize(),
        )
        // App 保留项：时间角标与收藏心形（V3 HTML 没有）
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.58f to Color.Transparent,
                        1f to Color(0xA8070A14),
                    )
                ),
        )
        Text(
            formatTime(run.createdAt),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 7.dp, bottom = 6.dp),
        )
        if (isFavorite) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .background(Color(0x66101319), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.Heart, Modifier.size(12.dp), tint = Color(0xFFFFCF2E), filled = true)
            }
        }
    }
}

@Composable
internal fun DiagCard(checks: List<Pair<String, String>>?, onRetry: () -> Unit) {
    WbCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "连接检查",
                style = MaterialTheme.typography.titleSmall,
                color = WbColors.Ink,
                modifier = Modifier.weight(1f),
            )
            WbChip("重新检查", false, onClick = onRetry)
        }
        Spacer(Modifier.height(6.dp))
        if (checks == null) {
            Text("检查中…", style = MaterialTheme.typography.bodySmall, color = WbColors.InkSoft)
        } else {
            checks.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(
                        label,
                        color = WbColors.InkSoft,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.width(72.dp),
                    )
                    Text(
                        value,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (value.startsWith("❌")) WbColors.Danger else WbColors.Ink,
                    )
                }
            }
        }
    }
}


/**
 * 首页工作流手动排序列表：拖动右侧手柄自由调整顺序，松手后立即写回排序并持久化。
 * items 使用调用方持有的 SnapshotStateList，保证拖动过程中跨位置移动时指针手势不中断。
 */
@Composable
internal fun TemplateSortList(
    api: WorkbenchApi,
    items: SnapshotStateList<TemplateInfo>,
    coverFor: (TemplateInfo) -> ImageRef?,
    onOrderCommitted: (List<String>) -> Unit,
) {
    val density = LocalDensity.current
    val stridePx = with(density) { 70.dp.toPx() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { tpl ->
            key(tpl.id) {
                val dragging = draggingId == tpl.id
                Box(
                    Modifier
                        .fillMaxWidth()
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragging) dragOffset else 0f
                        },
                ) {
                    TemplateSortRow(
                        api = api,
                        tpl = tpl,
                        cover = coverFor(tpl),
                        dragging = dragging,
                        onDragStart = {
                            draggingId = tpl.id
                            dragOffset = 0f
                        },
                        onDrag = { deltaY ->
                            if (draggingId == tpl.id) {
                                dragOffset += deltaY
                                val index = items.indexOfFirst { it.id == tpl.id }
                                if (index >= 0) {
                                    if (dragOffset > stridePx / 2f && index < items.lastIndex) {
                                        val moved = items.removeAt(index)
                                        items.add(index + 1, moved)
                                        dragOffset -= stridePx
                                    } else if (dragOffset < -stridePx / 2f && index > 0) {
                                        val moved = items.removeAt(index)
                                        items.add(index - 1, moved)
                                        dragOffset += stridePx
                                    }
                                }
                            }
                        },
                        onDragEnd = {
                            if (draggingId == tpl.id) {
                                draggingId = null
                                dragOffset = 0f
                                onOrderCommitted(items.map { it.id })
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TemplateSortRow(
    api: WorkbenchApi,
    tpl: TemplateInfo,
    cover: ImageRef?,
    dragging: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    Row(
        Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(shape)
            .background(if (dragging) WbColors.Surface2 else WbColors.Surface)
            .border(1.dp, if (dragging) WbColors.Blue.copy(alpha = 0.45f) else WbColors.Line, shape)
            .padding(start = 8.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(WbColors.Surface2),
        ) {
            if (cover != null) {
                AuthedImage(
                    api = api,
                    image = cover,
                    width = 180,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Image(
                    painter = painterResource(templateFallbackCover(tpl.id)),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                tpl.name,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, lineHeight = 18.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "${lookOf(tpl).tag} · ${templateMeta(tpl)}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .pointerInput(tpl.id) {
                    detectDragGestures(
                        onDragStart = { start() },
                        onDragEnd = { end() },
                        onDragCancel = { end() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            drag(dragAmount.y)
                        },
                    )
                }
                .semantics { contentDescription = "拖动排序 ${tpl.name}" },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(18.dp)) {
                val radius = 1.4.dp.toPx()
                val colGap = size.width * 0.34f
                val rowGap = size.height * 0.29f
                for (row in 0..2) {
                    for (col in 0..1) {
                        drawCircle(
                            color = if (dragging) WbColors.Blue else WbColors.InkFaint,
                            radius = radius,
                            center = Offset(
                                size.width / 2f + (col - 0.5f) * colGap,
                                size.height / 2f + (row - 1) * rowGap,
                            ),
                        )
                    }
                }
            }
        }
    }
}
