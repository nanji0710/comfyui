package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ───────────────────────── 方案 B 通用布局件 ───────────────────────── */

/** 方案 B 的二级页面导航栏：左返回、中标题、右动作，底部细分隔线。 */
@Composable
fun IosNavBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backLabel: String = "返回",
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(GlassColors.Surface2)
            .statusBarsPadding(),
    ) {
        Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp)) {
            Row(
                Modifier
                    .align(Alignment.CenterStart)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onBack)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                GlassIconView(GlassIcon.ArrowLeft, Modifier.size(19.dp), tint = GlassColors.Blue)
                Text(
                    backLabel,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = GlassColors.Blue,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                title,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 92.dp),
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Row(
                Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                content = trailing,
            )
        }
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
    }
}

/** 顶部蓝色文字动作（导航栏右侧：刷新 / 队列 / 全部复制 / 全部下线）。 */
@Composable
fun NavTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            fontWeight = FontWeight.Medium,
            color = if (enabled) GlassColors.Blue else GlassColors.InkFaint,
            maxLines = 1,
        )
    }
}

/** 四个主页面共用的大标题区（34sp 粗体标题 + 副标题 + 右侧操作）。 */
@Composable
fun LargeHead(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 34.sp,
                    lineHeight = 37.sp,
                    letterSpacing = (-1.1).sp,
                ),
                fontWeight = FontWeight.Bold,
                color = GlassColors.Ink,
                maxLines = 1,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = GlassColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = actions,
        )
    }
}

/** 线路状态胶囊：绿点=自动线路，橙点=强制公网兜底。 */
@Composable
fun RoutePill(
    label: String,
    latencyMs: Long,
    fallback: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (fallback) GlassColors.Warn else GlassColors.Green
    Row(
        modifier
            .heightIn(min = 44.dp)
            .liquidGlass(RoundedCornerShape(50), GlassTone.Frost, elevation = 3.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .background(dotColor.copy(alpha = 0.16f), CircleShape)
                .padding(2.dp)
                .background(dotColor, CircleShape)
        )
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
            fontWeight = FontWeight.Bold,
            color = GlassColors.Ink,
            maxLines = 1,
        )
        Text(
            if (latencyMs >= 0) "${latencyMs}ms" else "--",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
            color = if (latencyMs >= 800) GlassColors.Warn else GlassColors.InkSoft,
            maxLines = 1,
        )
    }
}

/** 蓝色渐变头像（用户名首字母）。 */
@Composable
fun GradientAvatar(
    text: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    corner: Dp = size / 2,
    guest: Boolean = false,
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .size(size)
            .shadow(6.dp, shape, clip = false, ambientColor = Color(0x330A7CFF), spotColor = Color(0x400A7CFF))
            .clip(shape)
            .background(
                Brush.linearGradient(
                    if (guest) listOf(Color(0xFF9ED6C8), Color(0xFF32A68C), Color(0xFF1D7C67))
                    else listOf(Color(0xFF78C7FF), GlassColors.Blue, Color(0xFF5359E8)),
                ),
                shape,
            )
            .border(1.5.dp, Color.White.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text.trim().take(1).uppercase().ifBlank { "?" },
            color = Color.White,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = (size.value * 0.36f).sp),
            fontWeight = FontWeight.Bold,
        )
    }
}

/** iOS 小状态胶囊。 */
@Composable
fun IosPill(
    text: String,
    color: Color,
    background: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        color = color,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 12.sp),
        fontWeight = FontWeight.Bold,
        maxLines = 1,
    )
}

/** 设置分组容器：白底、20dp 圆角、行内自动分隔。 */
@Composable
fun SettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .liquidGlass(RoundedCornerShape(20.dp), GlassTone.Frost, elevation = 4.dp),
        content = content,
    )
}

@Composable
fun SettingsDivider(startIndent: Dp = 58.dp) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = startIndent, end = 0.dp)
            .height(0.6.dp)
            .background(GlassColors.Line)
    )
}

/** 设置/资源分组行：彩色图标块 + 标题/副标题 + 右侧摘要/箭头。 */
@Composable
fun SettingsRow(
    icon: GlassIcon,
    title: String,
    onClick: (() -> Unit)? = null,
    subtitle: String? = null,
    iconTint: Color = GlassColors.Blue,
    iconBg: Color = GlassColors.BlueSoft,
    showChevron: Boolean = true,
    danger: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(
                enabled = enabled && onClick != null,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = { onClick?.invoke() },
            )
            .padding(horizontal = 13.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.55f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .background(iconBg, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            GlassIconView(icon, Modifier.size(18.dp), tint = iconTint)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (danger) GlassColors.Danger else GlassColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = GlassColors.InkSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            content = trailing,
        )
        if (showChevron) {
            Spacer(Modifier.width(4.dp))
            GlassChevron(Modifier.size(17.dp), tint = GlassColors.InkFaint)
        }
    }
}

/** 分组标题行（开始创作 / 最近作品 / 资源）。 */
@Composable
fun SectionHead(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionIcon: GlassIcon? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 2.dp, top = 17.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, letterSpacing = 0.3.sp),
            fontWeight = FontWeight.Bold,
            color = GlassColors.InkSoft,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onAction)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.Medium,
                    color = GlassColors.Blue,
                )
                if (actionIcon != null) {
                    GlassIconView(actionIcon, Modifier.size(14.dp), tint = GlassColors.Blue)
                }
            }
        }
    }
}

/** 参数选择胶囊：选中浅蓝底蓝字，普通账号显示小锁。 */
@Composable
fun ChoicePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showLock: Boolean = false,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .heightIn(min = 44.dp)
            .then(
                if (selected) {
                    Modifier
                        .background(GlassColors.BlueSoft, shape)
                        .border(1.dp, GlassColors.Blue.copy(alpha = 0.42f), shape)
                } else {
                    Modifier
                        .background(GlassColors.Surface2, shape)
                        .border(1.dp, GlassColors.Line, shape)
                }
            )
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                !enabled && !selected -> GlassColors.InkSoft.copy(alpha = 0.75f)
                selected -> GlassColors.BlueDeep
                else -> GlassColors.InkSoft
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showLock && !enabled) {
            GlassIconView(GlassIcon.Lock, Modifier.size(12.dp), tint = GlassColors.InkFaint)
        }
    }
}

/** 小动作按钮（任务卡/提示词卡底部：查看/取消/看作品/编辑/删除）。 */
@Composable
fun MiniButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = GlassColors.TextStrong,
    background: Color = GlassColors.Fill,
    enabled: Boolean = true,
    leadingIcon: GlassIcon? = null,
) {
    Row(
        modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(background)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leadingIcon != null) {
            GlassIconView(leadingIcon, Modifier.size(13.dp), tint = color)
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
        )
    }
}

/** 虚线圆角描边（参考图上传框）。 */
fun Modifier.dashedBorder(
    color: Color,
    width: Dp = 1.dp,
    radius: Dp = 15.dp,
): Modifier = this.drawBehind {
    val stroke = Stroke(
        width = width.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()), 0f),
    )
    drawRoundRect(
        color = color,
        topLeft = androidx.compose.ui.geometry.Offset(stroke.width / 2f, stroke.width / 2f),
        size = Size(size.width - stroke.width, size.height - stroke.width),
        cornerRadius = CornerRadius(radius.toPx(), radius.toPx()),
        style = stroke,
    )
}

/** 空态通用的浅色圆角图标底。 */
@Composable
fun EmptyOrb(
    icon: GlassIcon,
    modifier: Modifier = Modifier,
    tint: Color = GlassColors.Blue,
    background: Color = GlassColors.BlueSoft,
    size: Dp = 66.dp,
) {
    Box(
        modifier
            .size(size)
            .background(background, RoundedCornerShape(size / 3)),
        contentAlignment = Alignment.Center,
    ) {
        GlassIconView(icon, Modifier.size(size * 0.42f), tint = tint)
    }
}

/** 简单的居中空态块。 */
@Composable
fun EmptyState(
    icon: GlassIcon,
    title: String,
    message: String = "",
    modifier: Modifier = Modifier,
    tint: Color = GlassColors.Blue,
    background: Color = GlassColors.BlueSoft,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 34.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyOrb(icon, tint = tint, background = background)
        Spacer(Modifier.height(14.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
            fontWeight = FontWeight.Bold,
            color = GlassColors.Ink,
            textAlign = TextAlign.Center,
        )
        if (message.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = GlassColors.InkSoft,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            GlassButton(onClick = onAction, filled = true, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)) {
                Text(actionLabel, color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
