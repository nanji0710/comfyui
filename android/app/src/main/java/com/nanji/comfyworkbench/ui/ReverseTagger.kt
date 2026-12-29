package com.nanji.comfyworkbench.ui
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.ExpandCategory
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.ParamSpec
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.UploadImage
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.prepareImageBytesForUpload
import com.nanji.comfyworkbench.data.prepareImageForUpload
import com.nanji.comfyworkbench.data.randomSeedKeysForSubmit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 图片反推 + 自动扩写独立页面（对齐 V3 HTML）：
 * 选图 → 上传 input → WD14 识别英文标签 → 自动交给本机 Ollama 扩写 →
 * 输出框直接显示可编辑的自然语言提示词，可选择模型直接生成图片。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReverseTagPage(
    api: WorkbenchApi,
    templates: List<TemplateInfo>,
    autoSource: String? = null,
    onOpenTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var busy by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var expandError by remember { mutableStateOf<String?>(null) }
    var generateError by remember { mutableStateOf<String?>(null) }
    var rawTags by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var categories by remember { mutableStateOf<List<ExpandCategory>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var uploadedName by remember { mutableStateOf("") }
    var hasImage by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var modelOptions by remember { mutableStateOf<List<TemplateDetail>>(emptyList()) }
    var selectedModelId by remember { mutableStateOf("") }
    var sourceSheet by remember { mutableStateOf(false) }
    var gallerySheet by remember { mutableStateOf(false) }
    var modelSheet by remember { mutableStateOf(false) }
    var autoSourceHandled by remember { mutableStateOf(false) }
    var lastPrepared by remember { mutableStateOf<UploadImage?>(null) }
    var pipelineJob by remember { mutableStateOf<Job?>(null) }
    // 每次选图/识别递增；取消或重新选图后，旧协程即使刚好返回也不会写回过期结果。
    var pipelineSerial by remember { mutableStateOf(0) }
    var saved by remember { mutableStateOf(false) }

    /** 分类结果按九大分类拼接成生成用提示词；扩写失败时退回可编辑的原始标签。 */
    fun currentPrompt(): String {
        if (categories.isNotEmpty()) {
            val parts = categories
                .map { it.text.trim().trimEnd('。', '，', '；', ',', ';') }
                .filter { it.isNotBlank() }
            return if (parts.isEmpty()) "" else parts.joinToString("。") + "。"
        }
        return output.trim()
    }

    LaunchedEffect(Unit) {
        val list = templates
        val details = list.mapNotNull { info ->
            runCatching { api.template(info.id) }
                .getOrNull()
                ?.takeIf { detail -> detail.params.any { it.type == "text" && !isNegativeSpec(it) } }
        }
        modelOptions = details
        if (selectedModelId.isBlank()) {
            selectedModelId = details.firstOrNull()?.id.orEmpty()
        }
    }

    suspend fun runPipeline(prepared: UploadImage, serial: Int) {
        preview = runCatching {
            withContext(Dispatchers.IO) { decodePreviewBitmap(prepared.bytes) }
        }.getOrNull()
        if (serial != pipelineSerial) return
        hasImage = true
        error = null
        expandError = null
        generateError = null
        rawTags = ""
        output = ""
        categories = emptyList()
        saveError = null
        saving = false
        saved = false
        uploadedName = ""
        try {
            status = "上传图片…"
            uploadedName = api.uploadImage(
                prepared.bytes,
                "wd14_${System.currentTimeMillis()}.${prepared.extension}",
                prepared.mime,
            )
            if (serial != pipelineSerial) return
            status = "正在识别图片标签…"
            val tags = api.reverseTag(uploadedName).trim()
            if (serial != pipelineSerial) return
            rawTags = tags
            if (tags.isBlank()) {
                error = "没有识别出标签，可以换一张图再试"
                return
            }
            status = "正在按分类扩写提示词…"
            try {
                val expanded = api.expandPrompt(tags)
                if (serial != pipelineSerial) return
                if (expanded.categories.isNotEmpty()) {
                    categories = expanded.categories
                    output = ""
                } else {
                    categories = emptyList()
                    output = expanded.prompt.ifBlank { tags }
                }
                expandError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (serial != pipelineSerial) return
                expandError = e.message ?: "扩写失败：未知错误"
                categories = emptyList()
                output = tags
            }
        } finally {
            if (serial == pipelineSerial) {
                busy = false
                status = ""
            }
        }
    }

    fun launchPipeline(prepared: UploadImage, existingSerial: Int? = null) {
        if (generating || saving) return
        val serial = existingSerial ?: (pipelineSerial + 1).also { pipelineSerial = it }
        lastPrepared = prepared
        busy = true
        error = null
        pipelineJob = scope.launch {
            try {
                runPipeline(prepared, serial)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (serial == pipelineSerial) {
                    busy = false
                    status = ""
                    error = e.message ?: "识别失败：未知错误"
                }
            } finally {
                if (serial == pipelineSerial) pipelineJob = null
            }
        }
    }

    fun cancelPipeline() {
        pipelineSerial += 1
        pipelineJob?.cancel()
        pipelineJob = null
        busy = false
        status = ""
        error = "已取消识别，可重试"
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (busy || generating || saving) return@rememberLauncherForActivityResult
        val serial = pipelineSerial + 1
        pipelineSerial = serial
        busy = true
        status = "读取图片…"
        error = null
        pipelineJob = scope.launch {
            try {
                val prepared = prepareImageForUpload(context, uri)
                if (serial != pipelineSerial) return@launch
                busy = false
                launchPipeline(prepared, serial)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (serial == pipelineSerial) {
                    busy = false
                    status = ""
                    error = e.message ?: "读取图片失败"
                }
            }
        }
    }

    fun startFromGallery(image: ImageRef) {
        if (busy || generating || saving) return
        gallerySheet = false
        val serial = pipelineSerial + 1
        pipelineSerial = serial
        busy = true
        status = "读取作品…"
        error = null
        expandError = null
        generateError = null
        pipelineJob = scope.launch {
            try {
                val bytes = api.download(image)
                if (serial != pipelineSerial) return@launch
                val prepared = prepareImageBytesForUpload(bytes, image.filename)
                if (serial != pipelineSerial) return@launch
                busy = false
                launchPipeline(prepared, serial)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (serial == pipelineSerial) {
                    busy = false
                    status = ""
                    error = e.message ?: "读取作品失败"
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!autoSourceHandled && !autoSource.isNullOrBlank()) {
            autoSourceHandled = true
            if (autoSource == "从作品选择") {
                gallerySheet = true
            } else {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
    }

    fun retryExpand() {
        val tags = rawTags.trim()
        if (tags.isBlank() || busy) return
        busy = true
        expandError = null
        saveError = null
        status = "正在按分类扩写提示词…"
        scope.launch {
            try {
                val expanded = api.expandPrompt(tags)
                if (expanded.categories.isNotEmpty()) {
                    categories = expanded.categories
                    output = ""
                } else {
                    categories = emptyList()
                    output = expanded.prompt.ifBlank { tags }
                }
                expandError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                expandError = e.message ?: "扩写失败：未知错误"
                if (categories.isEmpty() && output.isBlank()) output = tags
            } finally {
                busy = false
                status = ""
            }
        }
    }

    fun generateWithModel() {
        val prompt = currentPrompt()
        if (prompt.isBlank() || busy || generating || saving) return
        val detail = modelOptions.firstOrNull { it.id == selectedModelId }
        if (detail == null) {
            generateError = "请先选择生成模型"
            return
        }
        val positive = detail.params.firstOrNull { it.type == "text" && !isNegativeSpec(it) }
        if (positive == null) {
            generateError = "这个模型没有正向提示词输入框，换一个模型试试"
            return
        }
        generating = true
        generateError = null
        scope.launch {
            try {
                val values = mutableMapOf<String, Any?>()
                val randomSeeds = mutableMapOf<String, Boolean>()
                detail.params.forEach { spec ->
                    if (spec.random) randomSeeds[spec.key] = true
                    values[spec.key] = when (spec.type) {
                        "number" -> spec.default ?: 0
                        "bool" -> spec.default ?: false
                        "select" -> (spec.default as? String)?.takeIf { it.isNotBlank() }
                            ?: spec.options.firstOrNull().orEmpty()
                        "image" -> uploadedName
                        else -> spec.default ?: ""
                    }
                }
                values[positive.key] = prompt
                val runId = api.generate(
                    detail.id,
                    submitValues(detail, values, randomSeeds),
                    1,
                    randomSeeds = randomSeedKeysForSubmit(detail, randomSeeds),
                )
                val startedAt = System.currentTimeMillis()
                WorkbenchStore.saveActiveRun(runId, detail.id, startedAt, prompt)
                GenerationIslandService.startForRun(context, runId, detail.name, startedAt, 1)
                generating = false
                onDismiss()
                onOpenTemplate(detail.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                generating = false
                generateError = e.message ?: "生成失败：未知错误"
            }
        }
    }

    fun saveToLibrary() {
        val prompt = currentPrompt()
        if (prompt.isBlank() || busy || generating || saving) return
        val edited = categories.filter { it.text.isNotBlank() }
        val fallbackLabel = edited.firstOrNull { it.key == "character" }?.text?.trim()?.take(12)
            ?: edited.firstOrNull()?.text?.trim()?.take(12)
            ?: "图片反推"
        saving = true
        saveError = null
        scope.launch {
            try {
                val generatedTitle = runCatching { api.generatePromptTitle(prompt, "positive") }
                    .getOrNull()?.trim().orEmpty()
                val label = generatedTitle.ifBlank { fallbackLabel }
                val result = api.createPrompt(
                    text = prompt,
                    label = label.take(60),
                    kind = "positive",
                    template = "图片反推",
                    shared = null,
                    categories = edited,
                )
                val message = when {
                    result.saved > 0 && result.skipped > 0 -> "已存入 ${result.saved} 条，跳过 ${result.skipped} 条重复"
                    result.saved > 0 -> "已保存到提示词库"
                    result.skipped > 0 || result.duplicate -> "提示词库已有，已跳过"
                    else -> "没有新增提示词"
                }
                if (result.saved > 0 || result.duplicate || result.skipped > 0) saved = true
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saveError = e.message ?: "保存失败：未知错误"
            } finally {
                saving = false
            }
        }
    }

    val busyLocked = busy || generating || saving
    val tagCount = remember(rawTags) {
        rawTags.split(Regex("[,\\n]")).count { it.isNotBlank() }
    }
    val infinite = rememberInfiniteTransition()
    val barProgress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
    )

    BackHandler(enabled = true) { if (!busyLocked) onDismiss() }

    Dialog(
        onDismissRequest = { if (!busyLocked) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize().background(WbColors.Bg)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                IosNavBar(
                    title = "图片反推",
                    backLabel = "返回",
                    onBack = { if (!busyLocked) onDismiss() },
                    trailing = {
                        if (hasImage && !busyLocked) {
                            NavTextButton(text = "重新选图", onClick = { sourceSheet = true })
                        }
                    },
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // 流程步骤：选图 → 识别 → 扩写
                    val stepIndex = when {
                        !hasImage && !busy -> 0
                        busy || rawTags.isBlank() -> 1
                        else -> 2
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("选图", "识别", "扩写").forEachIndexed { index, label ->
                            Row(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 34.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(if (index == stepIndex) WbColors.BlueSoft else WbColors.Surface)
                                    .border(
                                        1.dp,
                                        if (index == stepIndex) WbColors.Blue.copy(alpha = 0.36f) else WbColors.Line,
                                        RoundedCornerShape(50),
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    "${index + 1}  $label",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    fontWeight = if (index == stepIndex) FontWeight.Bold else FontWeight.SemiBold,
                                    color = when {
                                        index == stepIndex -> WbColors.BlueInk
                                        index < stepIndex -> WbColors.InkSoft
                                        else -> WbColors.InkFaint
                                    },
                                )
                            }
                        }
                    }

                    when {
                        busy -> {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(WbColors.Surface)
                                    .border(1.dp, WbColors.Line, RoundedCornerShape(22.dp))
                                    .padding(14.dp),
                            ) {
                                if (preview != null) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(180.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(WbColors.Fill),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            bitmap = preview!!,
                                            contentDescription = "正在处理的图片",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        Box(
                                            Modifier
                                                .matchParentSize()
                                                .background(Color(0x66000000)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CircularProgressIndicator(
                                                Modifier.size(26.dp),
                                                strokeWidth = 2.5.dp,
                                                color = Color.White,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        status.ifBlank { "处理中…" },
                                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = WbColors.Ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "请稍候",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        color = WbColors.InkSoft,
                                    )
                                }
                                Spacer(Modifier.height(9.dp))
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(WbColors.Track),
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(barProgress.coerceIn(0f, 1f))
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(WbColors.Blue),
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "识别过程中离开页面不会保留进度",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    color = WbColors.InkFaint,
                                )
                                Spacer(Modifier.height(12.dp))
                                WbButton(
                                    onClick = { cancelPipeline() },
                                    enabled = !generating && !saving,
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(vertical = 11.dp),
                                ) {
                                    Text(
                                        "取消识别",
                                        color = WbColors.InkSoft,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }

                        !hasImage -> {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(WbColors.Surface)
                                    .border(1.dp, WbColors.Line, RoundedCornerShape(22.dp))
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier
                                        .size(64.dp)
                                        .background(WbColors.BlueSoft, RoundedCornerShape(20.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WbIconView(WbIcon.Image, Modifier.size(28.dp), tint = WbColors.Blue)
                                }
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    "选择一张图片开始反推",
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = WbColors.Ink,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "读取图片内容并识别 WD14 标签，再按九大分类扩写成可编辑的中文提示词。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                                    color = WbColors.InkSoft,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(16.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ReverseSourceCard(
                                        icon = WbIcon.Image,
                                        tint = WbColors.Blue,
                                        background = WbColors.BlueSoft,
                                        title = "相册上传",
                                        sub = "从相册选一张图片",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                        },
                                    )
                                    ReverseSourceCard(
                                        icon = WbIcon.Image,
                                        tint = WbColors.Purple,
                                        background = WbColors.PurpleSoft,
                                        title = "从作品选择",
                                        sub = "使用已生成的作品",
                                        modifier = Modifier.weight(1f),
                                        onClick = { gallerySheet = true },
                                    )
                                }
                                error?.let { message ->
                                    Spacer(Modifier.height(14.dp))
                                    ReverseErrorCard(
                                        message = message,
                                        retry = if (lastPrepared != null && !busy) {
                                            { lastPrepared?.let { launchPipeline(it) } }
                                        } else null,
                                    )
                                }
                            }
                        }

                        else -> {
                            // 已选图（未在识别中）：预览 + 原始标签 + 可编辑结果 + 模型选择
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(190.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(WbColors.Fill),
                            ) {
                                if (preview != null) {
                                    Image(
                                        bitmap = preview!!,
                                        contentDescription = "待反推图片",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.matchParentSize(),
                                    )
                                }
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color(0x33000000), Color(0xAA08090C)),
                                            )
                                        ),
                                )
                                if (rawTags.isNotBlank()) {
                                    Row(
                                        Modifier
                                            .align(Alignment.TopStart)
                                            .padding(10.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(Color.White.copy(alpha = 0.16f))
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        WbIconView(WbIcon.Search, Modifier.size(13.dp), tint = Color.White)
                                        Text(
                                            "已识别 $tagCount 个标签",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                        )
                                    }
                                }
                                Row(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(10.dp)
                                        .heightIn(min = 36.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.White.copy(alpha = 0.16f))
                                        .clickable(enabled = !busyLocked, interactionSource = null, indication = null, role = Role.Button) {
                                            sourceSheet = true
                                        }
                                        .padding(horizontal = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    WbIconView(WbIcon.Image, Modifier.size(14.dp), tint = Color.White)
                                    Text(
                                        "更换图片",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }

                            error?.let { message ->
                                ReverseErrorCard(
                                    message = message,
                                    retry = if (lastPrepared != null && !busy) {
                                        { lastPrepared?.let { launchPipeline(it) } }
                                    } else null,
                                )
                            }

                            if (rawTags.isNotBlank()) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(WbColors.Surface)
                                        .border(1.dp, WbColors.Line, RoundedCornerShape(18.dp))
                                        .padding(12.dp),
                                ) {
                                    Text(
                                        "WD14 原始标签 · $tagCount 个",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = WbColors.InkSoft,
                                    )
                                    Spacer(Modifier.height(7.dp))
                                    Row(
                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        rawTags.split(Regex("[,\\n]"))
                                            .map { it.trim() }
                                            .filter { it.isNotBlank() }
                                            .forEach { tag ->
                                                Box(
                                                    Modifier
                                                        .clip(RoundedCornerShape(50))
                                                        .background(WbColors.Fill)
                                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                                ) {
                                                    Text(
                                                        tag,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                                        color = WbColors.InkSoft,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                    }
                                }
                            }

                            if (categories.isNotEmpty() || output.isNotBlank()) {
                                val fullPrompt = currentPrompt()
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(WbColors.Surface)
                                        .border(1.dp, WbColors.Line, RoundedCornerShape(18.dp))
                                        .padding(12.dp),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "完整提示词",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = WbColors.TextStrong,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Row(
                                            Modifier
                                                .heightIn(min = 36.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(WbColors.BlueSoft)
                                                .clickable(enabled = fullPrompt.isNotBlank(), interactionSource = null, indication = null, role = Role.Button) {
                                                    if (fullPrompt.isNotBlank()) {
                                                        clipboard.setText(AnnotatedString(fullPrompt))
                                                        Toast.makeText(context, "已复制提示词", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                                .padding(horizontal = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            WbIconView(WbIcon.Copy, Modifier.size(13.dp), tint = WbColors.BlueDeep)
                                            Text(
                                                "复制",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                                fontWeight = FontWeight.Bold,
                                                color = WbColors.BlueDeep,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    Text(
                                        fullPrompt.ifBlank { "（还没有内容）" },
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                                        color = WbColors.Ink,
                                    )
                                }

                                if (categories.isNotEmpty()) {
                                    Text(
                                        "九大分类扩写（逐条可编辑）",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = WbColors.InkSoft,
                                        modifier = Modifier.padding(start = 2.dp),
                                    )
                                    categories.forEach { item ->
                                        WbTextField(
                                            value = item.text,
                                            onValueChange = { updated ->
                                                categories = categories.map {
                                                    if (it.key == item.key) it.copy(text = updated) else it
                                                }
                                                saved = false
                                                generateError = null
                                                saveError = null
                                            },
                                            label = item.label,
                                            placeholder = "",
                                            minLines = 2,
                                            maxLines = 5,
                                            modifier = Modifier.fillMaxWidth(),
                                            enabled = !busyLocked,
                                        )
                                    }
                                } else {
                                    WbTextField(
                                        value = output,
                                        onValueChange = {
                                            output = it
                                            saved = false
                                            generateError = null
                                            saveError = null
                                        },
                                        label = "",
                                        placeholder = "自动识别并扩写后的提示词会显示在这里",
                                        minLines = 5,
                                        maxLines = 10,
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !busyLocked,
                                    )
                                }

                                expandError?.let { message ->
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(WbColors.RedSoft)
                                            .border(1.dp, WbColors.Danger.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                                            .padding(11.dp),
                                    ) {
                                        Text(
                                            "扩写失败：$message",
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                            color = WbColors.Danger,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        WbButton(
                                            onClick = { retryExpand() },
                                            enabled = !busyLocked,
                                            modifier = Modifier.fillMaxWidth(),
                                            contentPadding = PaddingValues(vertical = 10.dp),
                                        ) {
                                            WbIconView(WbIcon.Refresh, Modifier.size(15.dp), tint = WbColors.BlueDeep)
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "重试扩写",
                                                color = WbColors.BlueDeep,
                                                fontWeight = FontWeight.SemiBold,
                                                style = MaterialTheme.typography.labelLarge,
                                            )
                                        }
                                    }
                                }
                                saveError?.let { message ->
                                    Text(
                                        "保存失败：$message",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = WbColors.Danger,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                if (modelOptions.isNotEmpty()) {
                                    Text(
                                        "选择生成模型",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = WbColors.InkSoft,
                                        modifier = Modifier.padding(start = 2.dp),
                                    )
                                    val selectedModel = modelOptions.firstOrNull { it.id == selectedModelId }
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 46.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(WbColors.Surface)
                                            .border(1.dp, WbColors.Line, RoundedCornerShape(14.dp))
                                            .clickable(enabled = !busyLocked) { modelSheet = true }
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            selectedModel?.name ?: "选择模型",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                                            fontWeight = FontWeight.SemiBold,
                                            color = WbColors.Ink,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                        WbIconView(WbIcon.ChevronDown, Modifier.size(15.dp), tint = WbColors.InkSoft)
                                    }
                                } else {
                                    Text(
                                        "没有可用于生成的工作流",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        color = WbColors.InkFaint,
                                        modifier = Modifier.padding(start = 2.dp),
                                    )
                                }
                                generateError?.let { message ->
                                    Text(
                                        message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = WbColors.Danger,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }

                // 底部玻璃 dock：存进词库 / 生成图片（对齐 V3 HTML）
                if (hasImage && !busy && currentPrompt().isNotBlank()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                            .wbLiquidGlass(RoundedCornerShape(34.dp), elevation = 18.dp, strong = true)
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WbButton(
                            onClick = { saveToLibrary() },
                            enabled = !saved && !busyLocked && currentPrompt().isNotBlank(),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 12.dp),
                        ) {
                            if (saving) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = WbColors.BlueDeep)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "保存中…",
                                    color = WbColors.BlueDeep,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            } else {
                                WbIconView(
                                    if (saved) WbIcon.Check else WbIcon.Book,
                                    Modifier.size(15.dp),
                                    tint = WbColors.BlueDeep,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (saved) "已存入词库" else "存进词库",
                                    color = WbColors.BlueDeep,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                        WbButton(
                            onClick = { generateWithModel() },
                            enabled = !busyLocked && modelOptions.isNotEmpty() && currentPrompt().isNotBlank(),
                            filled = true,
                            modifier = Modifier.weight(1.15f),
                            contentPadding = PaddingValues(vertical = 12.dp),
                        ) {
                            if (generating) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "提交中…",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            } else {
                                WbIconView(WbIcon.Sparkles, Modifier.size(15.dp), tint = Color.White)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "生成图片",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (sourceSheet) {
        OptionSheet(
            title = "选择图片",
            options = listOf("相册上传", "从作品选择"),
            selected = null,
            onSelect = { option ->
                sourceSheet = false
                if (option == "从作品选择") {
                    gallerySheet = true
                } else {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            },
            onDismiss = { sourceSheet = false },
        )
    }

    if (gallerySheet) {
        GalleryImagePickerSheet(
            api = api,
            busyKey = null,
            error = null,
            onSelect = { image -> startFromGallery(image) },
            onDismiss = { gallerySheet = false },
        )
    }

    if (modelSheet) {
        OptionSheet(
            title = "选择生成模型",
            options = modelOptions.map { it.name },
            selected = modelOptions.firstOrNull { it.id == selectedModelId }?.name,
            onSelect = { name ->
                selectedModelId = modelOptions.firstOrNull { it.name == name }?.id.orEmpty()
                generateError = null
                modelSheet = false
            },
            onDismiss = { modelSheet = false },
        )
    }
}

@Composable
private fun ReverseSourceCard(
    icon: WbIcon,
    tint: Color,
    background: Color,
    title: String,
    sub: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .heightIn(min = 66.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(WbColors.Surface2)
            .border(1.dp, WbColors.Line, RoundedCornerShape(16.dp))
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(34.dp).background(background, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(icon, Modifier.size(18.dp), tint = tint)
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                maxLines = 1,
            )
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkSoft,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun ReverseErrorCard(
    message: String,
    retry: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(WbColors.RedSoft)
            .border(1.dp, WbColors.Danger.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WbIconView(WbIcon.Info, Modifier.size(15.dp), tint = WbColors.Danger)
        Text(
            message,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = WbColors.Danger,
            modifier = Modifier.weight(1f),
        )
        if (retry != null) {
            Text(
                "重试",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Blue,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = retry)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

private fun isNegativeSpec(spec: ParamSpec): Boolean =
    spec.key.contains("negative", ignoreCase = true) ||
        spec.label.contains("负面") ||
        spec.label.contains("反向")

/** 预览图按 2 的幂采样解码，避免主线程/整图解码大图或 GIF 造成卡顿与 OOM。 */
private fun decodePreviewBitmap(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / (sample * 2) >= 1280) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}
