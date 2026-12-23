package com.nanji.comfyworkbench.ui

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

/** 连接状态：压缩为一行悬浮玻璃胶囊（状态点 + 服务器 + 角色/剩余张数 + 圆形刷新钮）。 */
@Composable
internal fun ServiceCard(
    server: String,
    isAdmin: Boolean,
    accountIsAdmin: Boolean,
    remaining: Int?,
    loading: Boolean,
    lanHint: String?,
    onRefresh: () -> Unit,
) {
    val refreshHighlight = rememberInteractiveHighlight(intensity = 0.7f)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 2.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .wbLiquidGlass(RoundedCornerShape(50), elevation = 10.dp)
                .padding(start = 12.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                Modifier
                    .size(11.dp)
                    .background(WbColors.Green.copy(alpha = 0.20f), CircleShape)
                    .padding(2.dp)
                    .background(WbColors.Green, CircleShape),
            )
            Text(
                server,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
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
            Box(
                Modifier
                    .size(34.dp)
                    .wbPressScale(refreshHighlight, grow = true, amount = 0.07f)
                    .wbLiquidGlass(CircleShape, elevation = 6.dp, strong = true)
                    .clickable(enabled = !loading, interactionSource = null, indication = null, role = Role.Button, onClick = onRefresh)
                    .semantics { contentDescription = if (loading) "正在刷新" else "刷新工作流" }
                    .then(refreshHighlight.modifier)
                    .then(refreshHighlight.gestureModifier),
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
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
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
                Brush.linearGradient(
                    0f to Color(0xFF12265A),
                    0.55f to Color(0xFF0B5BD3),
                    1f to WbColors.Blue,
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.06f)),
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
                    colors = listOf(Color.White.copy(alpha = 0.18f), Color.Transparent),
                    center = Offset(w * 0.88f, h * 0.04f),
                    radius = w * 0.48f,
                ),
                radius = w * 0.48f,
                center = Offset(w * 0.88f, h * 0.04f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF7BE1FF).copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(w * 0.62f, h * 1.08f),
                    radius = w * 0.50f,
                ),
                radius = w * 0.50f,
                center = Offset(w * 0.62f, h * 1.08f),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.06f),
                radius = w * 0.22f,
                center = Offset(w * 0.80f, h * 0.42f),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.08f),
                radius = w * 0.11f,
                center = Offset(w * 0.95f, h * 0.76f),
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
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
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
    // status=running 即使 executing=false 也只是收尾/批次间隙，不能显示成「排队中」。
    val generating = run.status == "running" || run.isActuallyGenerating
    val progressKnown = generating && run.progress in 0..100
    val finishing = generating && run.remainingCount == 0
    val statusLine = when {
        finishing -> "正在保存生成结果…"
        generating -> "正在生成…"
        run.status == "queued" -> "准备提交到队列…"
        else -> "排队中，等待前序任务完成…"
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
                    if (generating) "实况 · 正在生成" else "实况 · 排队中",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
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
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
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
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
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
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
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
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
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

private data class TemplatePalette(val start: Color, val end: Color, val glow: Color)

private fun templatePalette(tpl: TemplateInfo): TemplatePalette {
    val seed = (tpl.id.ifBlank { tpl.name }).hashCode() and 0x7fffffff
    return when (seed % 4) {
        0 -> TemplatePalette(Color(0xFF4CA9FF), Color(0xFF0A7CFF), Color(0xFFB8E0FF))
        1 -> TemplatePalette(Color(0xFF9B93FF), Color(0xFF5B54E8), Color(0xFFDAD6FF))
        2 -> TemplatePalette(Color(0xFFFFB85C), Color(0xFFEE8620), Color(0xFFFFE4BC))
        else -> TemplatePalette(Color(0xFF58D994), Color(0xFF1FA657), Color(0xFFC1F2D7))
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

@Composable
internal fun FeaturedTemplateCard(tpl: TemplateInfo, onClick: () -> Unit) {
    val look = lookOf(tpl)
    HeroCardSurface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 136.dp),
        onClick = onClick,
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
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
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
        Spacer(Modifier.height(14.dp))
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
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
            color = Color.White.copy(alpha = 0.84f),
            maxLines = 1,
        )
        Spacer(Modifier.height(13.dp))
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

@Composable
internal fun TemplateCard(
    tpl: TemplateInfo,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = templatePalette(tpl)
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 118.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(palette.start, palette.end)))
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.glow.copy(alpha = 0.36f), Color.Transparent),
                    center = Offset(w * 0.88f, h * 0.16f),
                    radius = w * 0.62f,
                ),
                radius = w * 0.62f,
                center = Offset(w * 0.88f, h * 0.16f),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.08f),
                radius = w * 0.30f,
                center = Offset(w * 0.16f, h * 0.22f),
            )
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.55f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.20f),
                ),
            )
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 13.dp, end = 13.dp, top = 12.dp, bottom = 12.dp),
        ) {
            Text(
                tpl.name,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 19.sp),
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                templateMeta(tpl),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = Color.White.copy(alpha = 0.86f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
    val highlight = rememberInteractiveHighlight(intensity = 0.7f)
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .heightIn(min = 46.dp)
            .wbPressScale(highlight, grow = true, amount = 0.055f)
            .wbLiquidGlass(shape, elevation = 9.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .padding(start = 6.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(iconBg.copy(alpha = 0.72f), iconBg))),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(icon, Modifier.size(14.dp), tint = iconTint)
        }
        Text(
            title,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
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
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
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
