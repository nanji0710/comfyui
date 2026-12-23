package com.nanji.comfyworkbench.ui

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

@Composable
internal fun ServiceCard(
    server: String,
    isAdmin: Boolean,
    accountIsAdmin: Boolean,
    remaining: Int?,
    count: Int,
    loading: Boolean,
    updatedAt: Long,
    lanHint: String?,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 2.dp)
            .liquidGlass(RoundedCornerShape(17.dp), WbTone.Surface, elevation = 4.dp)
            .padding(start = 10.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(36.dp)
                .background(WbColors.GreenSoft, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(WbIcon.Wifi, Modifier.size(20.dp), tint = WbColors.OkInk)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (loading) "正在刷新…" else "已连接",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.Ink,
                )
                IosPill(
                    if (isAdmin || accountIsAdmin) "管理员" else "普通账号",
                    if (isAdmin || accountIsAdmin) WbColors.OkInk else WbColors.InkSoft,
                    if (isAdmin || accountIsAdmin) WbColors.GreenSoft else WbColors.Fill,
                )
                IosPill(
                    remaining?.let { "剩 $it 张" } ?: "不限张数",
                    WbColors.InkSoft,
                    WbColors.Fill,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                buildString {
                    append(server)
                    append(" · ")
                    append(count)
                    append(" 个工作流")
                    if (updatedAt > 0) append(" · ${formatClock(updatedAt)} 刷新")
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = WbColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (lanHint != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    lanHint,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = WbColors.Warn,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            Modifier
                .height(44.dp)
                .liquidGlass(RoundedCornerShape(50), WbTone.Surface, elevation = 4.dp)
                .clickable(enabled = !loading, interactionSource = null, indication = null, role = Role.Button, onClick = onRefresh)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (loading) {
                androidx.compose.material3.CircularProgressIndicator(
                    Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = WbColors.Blue,
                )
            } else {
                WbIconView(WbIcon.Refresh, Modifier.size(17.dp), tint = WbColors.BlueDeep)
            }
            Text(
                if (loading) "刷新中…" else "全局刷新",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.BlueDeep,
                maxLines = 1,
            )
        }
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
    val shape = RoundedCornerShape(22.dp)
    // status=running 即使 executing=false 也只是收尾/批次间隙，不能显示成「排队中」。
    val generating = run.status == "running" || run.isActuallyGenerating
    val progressKnown = generating && run.progress in 0..100
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF172450), Color(0xFF0E56C5), WbColors.Blue),
                )
            )
            .padding(13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .background(if (generating) Color(0xFF8FF2BA) else Color(0xFFFFD27A), CircleShape),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (generating) "实况 · 正在生成" else "实况 · 排队中",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                buildString {
                    if (pageLabel != null) append(pageLabel).append(" · ")
                    append(if (generating) "已运行" else "已等待")
                    append(" ${formatElapsed(elapsedSeconds)}")
                },
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = Color.White.copy(alpha = 0.76f),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(13.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(Color.White.copy(alpha = 0.15f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (generating) {
                    androidx.compose.material3.CircularProgressIndicator(
                        Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.27f),
                    )
                } else {
                    WbIconView(WbIcon.Clock, Modifier.size(24.dp), tint = Color.White)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val finishing = generating && run.remainingCount == 0
                Text(
                    if (finishing) "${run.templateName.ifBlank { "未命名工作流" }} · 即将完成"
                    else "${run.templateName.ifBlank { "未命名工作流" }} · 剩余 ${run.remainingCount} 张",
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val statusLine = when {
                    finishing -> "正在保存生成结果…"
                    generating -> "正在生成…"
                    run.status == "queued" -> "准备提交到队列…"
                    else -> "排队中，等待前序任务完成…"
                }
                Text(
                    "$statusLine · 共 ${run.totalCount} 张",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = Color.White.copy(alpha = 0.76f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(13.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f)) {
                LiveProgressBar(if (progressKnown) run.progress else null)
            }
            if (progressKnown) {
                Text(
                    "${run.progress}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpenTasks)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "查看任务",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
            Box(
                Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onCancel)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "取消生成",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.78f),
                )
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
            tint = WbColors.PurpleInk,
            bg = WbColors.PurpleSoft,
        )
        tpl.hasImage -> TemplateLook(
            tag = "图片处理",
            headline = "上传图片，\n直接生成",
            desc = "图片处理 · 按模板处理",
            icon = WbIcon.Image,
            tint = WbColors.PurpleInk,
            bg = WbColors.PurpleSoft,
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

@Composable
internal fun FeaturedTemplateCard(tpl: TemplateInfo, onClick: () -> Unit) {
    val look = lookOf(tpl)
    val shape = RoundedCornerShape(21.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp)
            .clip(shape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF12214C), Color(0xFF1655B4), Color(0xFF69C8FF)),
                    )
                ),
        )
        // 装饰圆环（仍在卡片裁剪范围内）
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(136.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xCC82D0FF).copy(alpha = 0.55f), Color.Transparent),
                        center = Offset(260f, 30f),
                        radius = 300f,
                    ),
                ),
        )
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp)
                .size(34.dp)
                .background(Color.White.copy(alpha = 0.92f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(WbIcon.ChevronRight, Modifier.size(17.dp), tint = Color(0xFF0C3B90))
        }
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = 13.dp, top = 11.dp, end = 54.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.16f))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            WbIconView(look.icon, Modifier.size(11.dp), tint = Color.White)
            Text(
                "推荐 · ${look.tag}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 13.dp, end = 54.dp, bottom = 11.dp),
        ) {
            Text(
                look.headline.replace("\n", ""),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    lineHeight = 23.sp,
                    letterSpacing = (-0.4).sp,
                ),
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "${tpl.name} · ${tpl.paramCount} 个参数",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun TemplateCard(
    tpl: TemplateInfo,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val look = lookOf(tpl)
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(min = 116.dp)
            .liquidGlass(RoundedCornerShape(18.dp), WbTone.Surface, elevation = 3.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(28.dp)
                    .background(look.bg, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(look.icon, Modifier.size(15.dp), tint = look.tint)
            }
            Spacer(Modifier.width(7.dp))
            Text(
                look.desc,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.InkFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            tpl.name,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 16.sp),
            fontWeight = FontWeight.Bold,
            color = WbColors.Ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "${tpl.paramCount} 个参数",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = WbColors.InkSoft,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            WbIconView(WbIcon.ChevronRight, Modifier.size(13.dp), tint = WbColors.Blue)
        }
    }
}

@Composable
internal fun ToolBarButton(
    icon: WbIcon,
    iconTint: Color,
    iconBg: Color,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .heightIn(min = 70.dp)
            .liquidGlass(RoundedCornerShape(17.dp), WbTone.Surface, elevation = 3.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .background(iconBg, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(icon, Modifier.size(16.dp), tint = iconTint)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            title,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
            fontWeight = FontWeight.Bold,
            color = WbColors.Ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RecentTile(
    api: WorkbenchApi,
    image: ImageRef,
    run: GalleryRun,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(17.dp)
    Box(
        Modifier
            .width(112.dp)
            .height(136.dp)
            .clip(shape)
            .background(WbColors.Surface3)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        AuthedImage(
            api = api,
            image = image,
            width = 300,
            contentDescription = run.templateName.ifBlank { image.filename },
            modifier = Modifier.matchParentSize(),
        )
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Color.Transparent,
                        1f to Color(0xA8070A14),
                    )
                ),
        )
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = 9.dp, end = 9.dp, bottom = 8.dp),
        ) {
            Text(
                run.templateName.ifBlank { "未命名工作流" },
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 10.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                formatTime(run.createdAt),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = Color.White.copy(alpha = 0.76f),
                maxLines = 1,
            )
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
