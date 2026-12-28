package com.nanji.comfyworkbench.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 图片反推 + 自动扩写底部弹层：
 * 选图 → 上传 input → WD14 识别英文标签 → 自动交给本机 Ollama 扩写 →
 * 输出框直接显示可编辑的自然语言提示词，可选择模型直接生成图片。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReverseTagSheet(
    api: WorkbenchApi,
    templates: List<TemplateInfo>,
    autoSource: String? = null,
    onOpenTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
    var autoSourceHandled by remember { mutableStateOf(false) }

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

    suspend fun runPipeline(prepared: UploadImage) {
        preview = runCatching {
            withContext(Dispatchers.IO) { decodePreviewBitmap(prepared.bytes) }
        }.getOrNull()
        hasImage = true
        error = null
        expandError = null
        generateError = null
        rawTags = ""
        output = ""
        categories = emptyList()
        saveError = null
        saving = false
        uploadedName = ""
        try {
            status = "上传图片…"
            uploadedName = api.uploadImage(
                prepared.bytes,
                "wd14_${System.currentTimeMillis()}.${prepared.extension}",
                prepared.mime,
            )
            status = "正在识别图片标签…"
            val tags = api.reverseTag(uploadedName).trim()
            rawTags = tags
            if (tags.isBlank()) {
                error = "没有识别出标签，可以换一张图再试"
                return
            }
            status = "正在按分类扩写提示词…"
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
                categories = emptyList()
                output = tags
            }
        } finally {
            busy = false
            status = ""
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (busy || generating) return@rememberLauncherForActivityResult
        busy = true
        status = "读取图片…"
        error = null
        scope.launch {
            try {
                val prepared = prepareImageForUpload(context, uri)
                runPipeline(prepared)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                busy = false
                status = ""
                error = e.message ?: "读取图片失败"
            }
        }
    }

    fun startFromGallery(image: ImageRef) {
        if (busy || generating) return
        gallerySheet = false
        busy = true
        status = "读取作品…"
        error = null
        expandError = null
        generateError = null
        scope.launch {
            try {
                val bytes = api.download(image)
                val prepared = prepareImageBytesForUpload(bytes, image.filename)
                runPipeline(prepared)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                busy = false
                status = ""
                error = e.message ?: "读取作品失败"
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

    BackHandler(enabled = true) { if (!busy && !generating && !saving) onDismiss() }

    ModalBottomSheet(
        onDismissRequest = { if (!busy && !generating && !saving) onDismiss() },
        sheetState = sheetState,
        containerColor = WbColors.Sheet,
        scrimColor = WbColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(WbColors.Handle))
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 22.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "图片反推",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = WbColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(WbColors.Fill)
                        .clickable(enabled = !busy && !generating && !saving, interactionSource = null, indication = null) { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    WbIconView(WbIcon.Close, Modifier.size(16.dp), tint = WbColors.InkSoft)
                }
            }
            Spacer(Modifier.height(14.dp))

            if (preview != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(WbColors.Fill),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = preview!!,
                        contentDescription = "待反推图片",
                        modifier = Modifier.fillMaxWidth().height(210.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            WbButton(
                onClick = {
                    if (!busy && !generating && !saving) sourceSheet = true
                },
                enabled = !busy && !generating && !saving,
                filled = !hasImage,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        status.ifBlank { "处理中…" },
                        color = if (!hasImage) Color.White else WbColors.BlueDeep,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                } else {
                    WbIconView(WbIcon.Image, Modifier.size(16.dp), tint = if (!hasImage) Color.White else WbColors.BlueDeep)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (hasImage) "重新选图" else "选择图片",
                        color = if (!hasImage) Color.White else WbColors.BlueDeep,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            error?.let {
                Spacer(Modifier.height(10.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = WbColors.Danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (categories.isNotEmpty() || output.isNotBlank() || (hasImage && !busy && rawTags.isNotBlank())) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "反推提示词（可编辑）",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.TextStrong,
                )
                if (categories.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    categories.forEach { item ->
                        Spacer(Modifier.height(6.dp))
                        WbTextField(
                            value = item.text,
                            onValueChange = { updated ->
                                categories = categories.map {
                                    if (it.key == item.key) it.copy(text = updated) else it
                                }
                                generateError = null
                                saveError = null
                            },
                            label = item.label,
                            placeholder = "",
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && !generating && !saving,
                        )
                    }
                } else {
                    Spacer(Modifier.height(6.dp))
                    WbTextField(
                        value = output,
                        onValueChange = { output = it; generateError = null; saveError = null },
                        label = "",
                        placeholder = "自动识别并扩写后的提示词会显示在这里",
                        minLines = 5,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && !generating && !saving,
                    )
                }
                expandError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "扩写失败：$message",
                        style = MaterialTheme.typography.bodySmall,
                        color = WbColors.Danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    WbButton(
                        onClick = { retryExpand() },
                        enabled = !busy && !generating && !saving,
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
                saveError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "保存失败：$message",
                        style = MaterialTheme.typography.bodySmall,
                        color = WbColors.Danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (modelOptions.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "选择生成模型",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.TextStrong,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        modelOptions.forEach { model ->
                            ChoicePill(
                                label = model.name,
                                selected = selectedModelId == model.id,
                                enabled = !busy && !generating && !saving,
                                onClick = { selectedModelId = model.id; generateError = null },
                            )
                        }
                    }
                }
                generateError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = WbColors.Danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(12.dp))
                WbButton(
                    onClick = { saveToLibrary() },
                    enabled = currentPrompt().isNotBlank() && !busy && !generating && !saving,
                    modifier = Modifier.fillMaxWidth(),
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
                        WbIconView(WbIcon.Book, Modifier.size(15.dp), tint = WbColors.BlueDeep)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "保存到词库",
                            color = WbColors.BlueDeep,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WbButton(
                        onClick = {
                            val prompt = currentPrompt()
                            if (prompt.isNotBlank()) {
                                clipboard.setText(AnnotatedString(prompt))
                                Toast.makeText(context, "已复制提示词", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = currentPrompt().isNotBlank() && !busy && !generating && !saving,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 12.dp),
                    ) {
                        WbIconView(WbIcon.Copy, Modifier.size(15.dp), tint = WbColors.BlueDeep)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "复制提示词",
                            color = WbColors.BlueDeep,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    WbButton(
                        onClick = { generateWithModel() },
                        enabled = currentPrompt().isNotBlank() && !busy && !generating && !saving && modelOptions.isNotEmpty(),
                        filled = true,
                        modifier = Modifier.weight(1.25f),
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
