package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.QueueRun

/**
 * V3 全局生成胶囊（对齐 HTML）：悬在底部导航上方，所有主 Tab 共享同一个任务状态。
 *
 * 进行中显示环形进度/阶段/耗时；完成后短暂变为「已完成 · 查看」；
 * 可收起成右侧迷你胶囊（HTML 的 collapsed 态），右侧关闭按钮仅隐藏该任务的胶囊提示。
 */
@Composable
internal fun GenerationCapsule(
    run: QueueRun,
    elapsedSeconds: Long,
    activeCount: Int = 1,
    collapsed: Boolean = false,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    onCollapse: () -> Unit = {},
    onExpand: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val active = run.isActive
    val progress = run.progress.takeIf { it in 0..100 }
    val shape = RoundedCornerShape(if (collapsed) 22.dp else 28.dp)
    val statusColor = when {
        active && run.displayStatus == "running" -> WbColors.Blue
        active -> WbColors.Warn
        run.status == "done" -> WbColors.Ok
        run.status == "partial" -> WbColors.Warn
        run.status == "cancelled" -> WbColors.InkSoft
        run.status == "error" -> WbColors.Danger
        else -> WbColors.InkSoft
    }
    val title = run.templateName.ifBlank { "未命名工作流" }
    val finishing = active && run.status == "running" && run.isFinishing
    val subtitle = when {
        active && run.displayStatus == "running" -> buildString {
            append(if (finishing) "正在保存生成结果" else "正在生成")
            progress?.let { append(" · $it%") }
            append(" · ${formatCapsuleElapsed(elapsedSeconds)}")
            if (activeCount > 1) append(" · 另有 ${activeCount - 1} 个任务")
        }
        active -> buildString {
            append("排队中 · 等待显卡空闲")
            if (activeCount > 1) append(" · 另有 ${activeCount - 1} 个任务")
        }
        run.status == "done" -> "已完成 · ${run.imageCount} 张 · 用时 ${formatCapsuleElapsed(elapsedSeconds)}"
        run.status == "partial" -> "部分完成 · ${run.imageCount}/${run.totalCount} 张 · 点击查看结果"
        run.status == "error" -> "生成失败 · 点击查看原因"
        run.status == "cancelled" -> "已取消 · 原计划 ${run.totalCount} 张"
        else -> "任务已结束 · 点击查看"
    }
    val finished = !active
    val shortStatus = when {
        active && run.displayStatus == "running" -> if (finishing) "正在保存生成结果 · ${progress ?: 100}%" else "正在生成 · ${progress ?: 0}%"
        active -> "排队中"
        run.status == "done" -> "已完成 · ${run.imageCount} 张"
        run.status == "partial" -> "部分完成"
        run.status == "error" -> "生成失败"
        run.status == "cancelled" -> "已取消"
        else -> "任务已结束"
    }
    val icon = when {
        active -> if (run.displayStatus == "running") WbIcon.Sparkles else WbIcon.Clock
        run.status == "done" -> WbIcon.Check
        run.status == "error" -> WbIcon.Info
        run.status == "cancelled" -> WbIcon.Close
        else -> WbIcon.List
    }

    if (collapsed) {
        Row(
            modifier
                .widthIn(max = 250.dp)
                .heightIn(min = 44.dp)
                .wbLiquidGlass(shape, elevation = 14.dp, strong = true)
                .clip(shape)
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
                .padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            CapsuleRing(26.dp, progress, active, icon, statusColor)
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    shortStatus,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = if (active && run.displayStatus == "running") WbColors.InkSoft else WbColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onExpand)
                    .semantics { contentDescription = "展开生成胶囊" },
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(
                    WbIcon.ChevronDown,
                    Modifier.size(16.dp).graphicsLayer { rotationZ = 180f },
                    tint = WbColors.InkSoft,
                )
            }
        }
        return
    }

    Box(
        modifier
            .fillMaxWidth()
            .wbLiquidGlass(shape, elevation = 14.dp, strong = true)
            .clip(shape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
                .padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CapsuleRing(36.dp, progress, active, icon, statusColor)
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp, lineHeight = 18.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = WbColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = WbColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (active && progress != null) {
                    Spacer(Modifier.height(5.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(WbColors.Track),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(progress.coerceIn(0, 100) / 100f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(50))
                                .background(statusColor),
                        )
                    }
                }
            }
            if (finished) {
                Row(
                    Modifier
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(50))
                        .background(WbColors.BlueSoft)
                        .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        if (run.status == "cancelled") "任务" else "查看",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.BlueInk,
                        maxLines = 1,
                    )
                    WbIconView(WbIcon.ChevronRight, Modifier.size(13.dp), tint = WbColors.BlueInk)
                }
            } else {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onCollapse)
                        .semantics { contentDescription = "收起生成胶囊" },
                    contentAlignment = Alignment.Center,
                ) {
                    WbIconView(WbIcon.ChevronDown, Modifier.size(16.dp), tint = WbColors.InkSoft)
                }
            }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = "关闭任务提示" },
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.Close, Modifier.size(17.dp), tint = WbColors.InkFaint)
            }
        }
    }
}

@Composable
private fun CapsuleRing(
    size: Dp,
    progress: Int?,
    active: Boolean,
    icon: WbIcon,
    color: Color,
) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        if (active && progress != null) {
            Canvas(Modifier.size(size - 10.dp)) {
                val stroke = 2.4.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
                drawArc(
                    color = color.copy(alpha = 0.22f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = 360f * (progress.coerceIn(0, 100) / 100f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            Text(
                "${progress.coerceIn(0, 100)}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                fontWeight = FontWeight.Bold,
                color = color,
            )
        } else if (active) {
            CircularProgressIndicator(
                Modifier.size(size * 0.5f),
                strokeWidth = 2.dp,
                color = color,
                trackColor = color.copy(alpha = 0.22f),
            )
        } else {
            WbIconView(icon, Modifier.size(size * 0.5f), tint = color)
        }
    }
}

private fun formatCapsuleElapsed(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val min = safe / 60
    val sec = safe % 60
    return if (min > 0) "%d:%02d".format(min, sec) else "${sec}s"
}
