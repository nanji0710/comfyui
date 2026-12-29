package com.nanji.comfyworkbench.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * V3 统一骨架屏：所有首次加载都复用同一条 shimmer，刷新时保留已有内容。
 * 不伪造业务文案，只占位卡片/网格的轮廓。
 */
@Composable
internal fun WbSkeleton(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
    baseColor: Color = WbColors.Surface3,
    highlightColor: Color = WbColors.Surface2,
) {
    val transition = rememberInfiniteTransition(label = "wb-skeleton")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wb-skeleton-shimmer",
    )
    val base = baseColor
    val highlight = highlightColor
    Box(
        modifier
            .clip(shape)
            .background(base),
    ) {
        Box(
            Modifier
                .matchParentSize()
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color.Transparent,
                            highlight.copy(alpha = 0.92f),
                            Color.Transparent,
                        ),
                        start = Offset(-600f + 1800f * progress, 0f),
                        end = Offset(-200f + 1800f * progress, 0f),
                    )
                ),
        )
    }
}

@Composable
internal fun WbSkeletonCard(
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 104.dp,
) {
    WbSkeleton(
        modifier = modifier.fillMaxWidth().height(height),
        shape = RoundedCornerShape(20.dp),
    )
}
