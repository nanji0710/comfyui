package com.nanji.comfyworkbench.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.GenerationIsland
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.Notifications
import com.nanji.comfyworkbench.data.ParamSpec
import com.nanji.comfyworkbench.data.PromptPack
import com.nanji.comfyworkbench.data.PromptThemeOption
import com.nanji.comfyworkbench.data.QueueRun
import com.nanji.comfyworkbench.data.RunInfo
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.prepareImageBytesForUpload
import com.nanji.comfyworkbench.data.prepareImageForUpload
import com.nanji.comfyworkbench.data.randomSeedKeysForSubmit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.math.BigDecimal


/* ───────────────────────── 生成中 / 完成 / 取消 ───────────────────────── */

@Composable
internal fun GeneratingView(
    api: WorkbenchApi,
    template: TemplateDetail,
    run: RunInfo?,
    liveRun: QueueRun?,
    busy: Boolean,
    error: String?,
    currentRunId: String?,
    startedAt: Long,
    nowMs: Long,
    promptText: String,
    onBack: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenGallery: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onAdjust: () -> Unit,
    onGoCreate: () -> Unit,
) {
    val detailStatus = run?.status
    val liveStatus = liveRun?.status
    val detailTerminal = detailStatus != null && detailStatus != "queued" && detailStatus != "running"
    val status = when {
        detailTerminal -> detailStatus
        liveStatus == "queued" || liveStatus == "running" -> liveStatus
        liveRun != null -> detailStatus ?: "running"
        else -> detailStatus
    }
    val progress = liveRun?.progress?.takeIf { it in 0..100 }
        ?: run?.progress?.takeIf { it in 0..100 }
        ?: -1
    val done = status == "done"
    val partial = status == "partial"
    val cancelled = status == "cancelled"
    val images = remember(run) {
        run?.items?.flatMap { it.images }?.distinctBy { favKey(it) }.orEmpty()
    }
    // partial（部分完成）：已经出图就按结果页展示已成功的图，并提示失败张数；一张都没出才走失败页。
    val partialWithImages = partial && images.isNotEmpty()
    val completed = done || partialWithImages
    val failed = status == "error" || (partial && !partialWithImages) ||
        (!busy && run == null && error != null)
    val title = when {
        done -> "生成完成"
        partialWithImages -> "部分完成"
        else -> "生成任务"
    }
    val elapsedSec = ((nowMs - startedAt) / 1000).coerceAtLeast(0)
    val liveWaiting = liveRun?.displayStatus == "queued"
    val liveFinishing = liveRun?.isFinishing == true && !liveWaiting

    Column(Modifier.fillMaxSize()) {
        IosNavBar(
            title = title,
            backLabel = "返回",
            onBack = onBack,
            trailing = { NavTextButton("队列", onClick = onOpenTasks) },
        )
        Box(Modifier.weight(1f)) {
            when {
                completed -> DoneBody(
                    api = api,
                    template = template,
                    run = run,
                    images = images,
                    promptText = promptText,
                    elapsedSec = elapsedSec,
                    partial = partialWithImages,
                    onOpenGallery = onOpenGallery,
                    onRetry = onRetry,
                )
                cancelled -> CancelBody()
                failed -> FailedBody(
                    message = error
                        ?: run?.items?.firstOrNull { !it.error.isNullOrBlank() }?.error
                        ?: if (status == "partial") "部分图片生成失败，参数已保留。" else "未产生图片，参数已保留。",
                )
                else -> RunningBody(
                    template = template,
                    promptText = promptText,
                    elapsedSec = elapsedSec,
                    queued = status == "queued" || liveWaiting ||
                        (run == null && liveRun == null && currentRunId == null),
                    finishing = liveFinishing,
                    progress = progress,
                    error = error,
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(WbColors.Surface2)
                .navigationBarsPadding(),
        ) {
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    completed -> {
                        SoftActionButton("继续调整", onClick = onAdjust, modifier = Modifier.weight(0.72f))
                        WbButton(
                            onClick = onOpenGallery,
                            filled = true,
                            modifier = Modifier.weight(1.28f),
                            contentPadding = PaddingValues(vertical = 14.dp),
                        ) {
                            Text("查看作品", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        }
                    }
                    cancelled -> {
                        SoftActionButton("返回创作", onClick = onGoCreate, modifier = Modifier.weight(0.72f))
                        WbButton(
                            onClick = onRetry,
                            filled = true,
                            modifier = Modifier.weight(1.28f),
                            contentPadding = PaddingValues(vertical = 14.dp),
                        ) {
                            Text("重新生成", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        }
                    }
                    failed -> {
                        SoftActionButton("继续调整", onClick = onAdjust, modifier = Modifier.weight(0.72f))
                        WbButton(
                            onClick = onRetry,
                            filled = true,
                            modifier = Modifier.weight(1.28f),
                            contentPadding = PaddingValues(vertical = 14.dp),
                        ) {
                            Text("重新生成", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        }
                    }
                    else -> {
                        SoftActionButton(
                            text = "取消生成",
                            onClick = onCancel,
                            modifier = Modifier.weight(0.72f),
                            color = WbColors.Danger,
                            background = WbColors.RedSoft,
                            enabled = currentRunId != null && busy,
                        )
                        WbButton(
                            onClick = onOpenTasks,
                            filled = true,
                            modifier = Modifier.weight(1.28f),
                            contentPadding = PaddingValues(vertical = 14.dp),
                        ) {
                            Text("查看任务队列", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunningBody(
    template: TemplateDetail,
    promptText: String,
    elapsedSec: Long,
    queued: Boolean,
    finishing: Boolean = false,
    progress: Int = -1,
    error: String?,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 18.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp)
                .height(245.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFFDFEEFF), Color(0xFF82B8FF), Color(0xFF4355D9)),
                    )
                ),
        ) {
            Column(
                Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x45101E3C))
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(6.dp).background(Color(0xFF8FF2BA), CircleShape))
                        Text(
                            when {
                                queued -> "等待显卡空闲"
                                finishing -> "正在保存生成结果"
                                progress in 0..100 -> "模型正在生成 · $progress%"
                                else -> "模型正在生成"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatFormElapsed(elapsedSec),
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x3D101E3C))
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                }
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(86.dp)
                        .background(Color.White.copy(alpha = 0.14f), CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        Modifier.size(53.dp),
                        strokeWidth = 4.dp,
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.26f),
                    )
                }
                Column {
                    Text(
                        "${template.name} · ${when { queued -> "等待中"; finishing -> "正在保存结果"; else -> "正在作画" }}",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            letterSpacing = (-0.5).sp,
                        ),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        promptText.ifBlank { "（未填写提示词）" },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = Color.White.copy(alpha = 0.77f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) {
            WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    StepItem("已提交", done = true, now = false, number = null, modifier = Modifier.weight(1f))
                    StepConnector(active = true)
                    StepItem("生成中", done = false, now = true, number = 2, modifier = Modifier.weight(1f))
                    StepConnector(active = false)
                    StepItem("完成通知", done = false, now = false, number = 3, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(WbColors.Surface2, RoundedCornerShape(15.dp))
                        .padding(horizontal = 13.dp, vertical = 12.dp),
                ) {
                    Text(
                        "本次提示词",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            letterSpacing = 0.4.sp,
                        ),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.InkFaint,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        promptText.ifBlank { "（未填写提示词）" },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = WbColors.TextStrong,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (error != null) {
            Text(
                error,
                color = WbColors.Danger,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                modifier = Modifier.padding(horizontal = 20.dp).padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun StepItem(
    label: String,
    done: Boolean,
    now: Boolean,
    number: Int?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(26.dp)
                .background(
                    when {
                        done -> WbColors.Blue
                        now -> WbColors.Blue
                        else -> WbColors.Surface3
                    },
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                done -> WbIconView(WbIcon.Check, Modifier.size(13.dp), tint = Color.White)
                now && number != null -> Text(
                    number.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                number != null -> Text(
                    number.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.InkSoft,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = if (now) FontWeight.Bold else FontWeight.Medium,
            color = if (now) WbColors.BlueDeep else WbColors.InkSoft,
            maxLines = 1,
        )
    }
}

@Composable
private fun StepConnector(active: Boolean) {
    Box(
        Modifier
            .padding(top = 12.dp)
            .width(18.dp)
            .height(2.dp)
            .background(if (active) WbColors.Blue else WbColors.Surface3),
    )
}

@Composable
private fun DoneBody(
    api: WorkbenchApi,
    template: TemplateDetail,
    run: RunInfo?,
    images: List<ImageRef>,
    promptText: String,
    elapsedSec: Long,
    partial: Boolean = false,
    onOpenGallery: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savingAll by remember { mutableStateOf(false) }
    val columns = if (images.size > 4) 4 else 2
    val negativePrompt = run?.params?.let { params ->
        template.params.firstOrNull { spec ->
            spec.type == "text" && (
                spec.key.contains("negative", true) ||
                    spec.label.contains("负面") ||
                    spec.label.contains("反向")
                )
        }?.let { spec -> params[spec.key]?.toString().orEmpty() }.orEmpty()
    }.orEmpty()
    val galleryRun = remember(run, template.id, template.name, images, promptText, negativePrompt) {
        GalleryRun(
            id = run?.id.orEmpty(),
            templateId = run?.templateId?.takeIf { it.isNotBlank() } ?: template.id,
            templateName = run?.templateName?.takeIf { it.isNotBlank() } ?: template.name,
            createdAt = run?.createdAt ?: 0.0,
            images = images,
            prompt = promptText,
            negative = negativePrompt,
            params = run?.params.orEmpty(),
        )
    }
    val viewerItems = remember(galleryRun) { images.map { GalleryItem(it, galleryRun) } }
    var viewerItem by remember { mutableStateOf<GalleryItem?>(null) }
    var favorites by remember { mutableStateOf(WorkbenchStore.favorites ?: emptySet()) }
    val failedItems = remember(run) { run?.items.orEmpty().filter { !it.error.isNullOrBlank() } }
    val canNotifyNow = remember { Notifications.canNotify(context) }
    val notificationText = when {
        !canNotifyNow -> "通知权限未开启"
        partial -> "部分完成通知已发送"
        else -> "已发送"
    }

    fun saveAllToAlbum() {
        if (images.isEmpty() || savingAll) return
        savingAll = true
        scope.launch {
            var ok = 0
            var lastError: String? = null
            try {
                for (image in images) {
                    try {
                        val bytes = api.download(image)
                        saveImageToGallery(context, bytes, image.filename)
                        ok += 1
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e.message
                    }
                }
            } finally {
                savingAll = false
            }
            Toast.makeText(
                context,
                if (ok > 0) "已保存 $ok 张到相册" + (lastError?.let { "，${images.size - ok} 张失败" } ?: "")
                else "保存失败：${lastError ?: "未知错误"}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 18.dp),
    ) {
        Column(Modifier.padding(horizontal = 18.dp).padding(top = 14.dp)) {
            Text(
                if (partial) "部分作品完成了" else "作品完成了",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 25.sp,
                    letterSpacing = (-0.7).sp,
                ),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                "${template.name} · ${images.size} 张 · 用时 ${formatFormElapsed(elapsedSec)} · 已保存到图库",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = WbColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (partial) {
            val failReason = failedItems.firstOrNull()?.error?.trim()?.take(80).orEmpty()
            Row(
                Modifier
                    .padding(horizontal = 16.dp)
                    .padding(top = 10.dp)
                    .fillMaxWidth()
                    .background(WbColors.OrangeSoft, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                WbIconView(WbIcon.Info, Modifier.size(15.dp), tint = WbColors.WarnInk)
                Text(
                    if (failedItems.isNotEmpty()) {
                        "本次有 ${failedItems.size} 张未生成" + (failReason.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "") +
                            "。已成功的图片保留在上方。"
                    } else {
                        "部分图片生成失败，已成功的图片保留在上方。"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = WbColors.WarnInk,
                )
            }
        }
        if (images.isEmpty()) {
            EmptyState(
                icon = WbIcon.Image,
                title = "任务已完成",
                message = "没有可显示的图片，请到任务队列查看。",
            )
        } else {
            Column(
                Modifier.padding(horizontal = 16.dp).padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                images.chunked(columns).forEachIndexed { rowIndex, row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (columns > 2) 7.dp else 9.dp)) {
                        row.forEachIndexed { colIndex, image ->
                            val index = rowIndex * columns + colIndex
                            Box(
                                Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(if (columns > 2) 15.dp else 20.dp))
                                    .background(WbColors.Surface3)
                                    .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                        viewerItem = viewerItems.getOrNull(index) ?: GalleryItem(image, galleryRun)
                                    },
                            ) {
                                AuthedImage(
                                    api = api,
                                    image = image,
                                    width = 600,
                                    contentDescription = "${template.name} 生成结果",
                                    modifier = Modifier.matchParentSize(),
                                )
                                Text(
                                    "%02d".format(index + 1),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = WbColors.Ink,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(9.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(WbColors.Surface.copy(alpha = 0.92f))
                                        .padding(horizontal = 7.dp, vertical = 4.dp),
                                )
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SoftActionButton(
                        text = if (savingAll) "保存中…" else if (images.size > 1) "全部保存到相册" else "保存到相册",
                        onClick = { saveAllToAlbum() },
                        modifier = Modifier.weight(1f),
                        enabled = !savingAll,
                    )
                    WbButton(
                        onClick = { if (!savingAll) onRetry() },
                        filled = true,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 12.dp),
                    ) {
                        WbIconView(WbIcon.Sparkles, Modifier.size(15.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("再来一张", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }
        WbCard(
            Modifier.padding(horizontal = 16.dp).padding(top = 11.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        ) {
            ResultInfoRow("工作流", template.name)
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
            ResultInfoRow("提示词", promptText.ifBlank { "—" })
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
            ResultInfoRow("完成通知", notificationText)
        }
    }
    viewerItem?.let { item ->
        GalleryViewer(
            api = api,
            items = viewerItems,
            startIndex = viewerItems.indexOfFirst { favKey(it.image) == favKey(item.image) }.coerceAtLeast(0),
            favorites = favorites,
            onFavorites = { updated ->
                favorites = updated
                WorkbenchStore.updateFavorites(updated)
            },
            onClose = { viewerItem = null },
        )
    }
}

@Composable
private fun ResultInfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = WbColors.InkSoft,
            modifier = Modifier.width(68.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CancelBody() {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 26.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyOrb(WbIcon.Close, tint = WbColors.Danger, background = WbColors.RedSoft)
                Spacer(Modifier.height(14.dp))
                Text(
                    "已取消生成",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.Ink,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    "参数已保留，可调整后重试。",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    color = WbColors.InkSoft,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun FailedBody(message: String) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 26.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyOrb(WbIcon.Info, tint = WbColors.Danger, background = WbColors.RedSoft)
                Spacer(Modifier.height(14.dp))
                Text(
                    "生成失败",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.Ink,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    color = WbColors.InkSoft,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

