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


/* ───────────────────────── 参数控件 ───────────────────────── */

@Composable
internal fun ChoiceField(
    spec: ParamSpec,
    value: String?,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    var sheet by remember { mutableStateOf(false) }
    val current = value.orEmpty().ifBlank { spec.options.firstOrNull().orEmpty() }
    val shortOptions = spec.options.size <= 4 && spec.options.sumOf { it.length } <= 26
    if (shortOptions) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    spec.label,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.TextStrong,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!enabled) {
                    WbIconView(WbIcon.Lock, Modifier.size(12.dp), tint = WbColors.InkFaint)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (spec.options.size <= 3 && spec.options.sumOf { it.length } <= 20) {
                val selectedIndex = spec.options.indexOf(current).coerceAtLeast(0)
                WbSegmented(
                    options = spec.options,
                    selectedIndex = selectedIndex,
                    onSelect = { onChange(spec.options[it]) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                )
            } else {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    spec.options.forEach { option ->
                        ChoicePill(
                            label = option,
                            selected = option == current,
                            onClick = { onChange(option) },
                            enabled = enabled,
                            showLock = true,
                        )
                    }
                }
            }
        }
        return
    }

    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(enabled = enabled) { sheet = true }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            spec.label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = WbColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            current,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = WbColors.InkSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 136.dp),
        )
        Spacer(Modifier.width(6.dp))
        if (!enabled) {
            Box(
                Modifier
                    .size(24.dp)
                    .background(WbColors.Fill, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.Lock, Modifier.size(12.dp), tint = WbColors.InkSoft)
            }
            Spacer(Modifier.width(5.dp))
        }
        WbChevron(Modifier.size(16.dp))
    }
    if (sheet && enabled) {
        OptionSheet(
            title = spec.label,
            options = spec.options,
            selected = current,
            onSelect = onChange,
            onDismiss = { sheet = false },
            optionNotes = spec.optionNotes,
        )
    }
}

@Composable
internal fun ParamField(
    api: WorkbenchApi,
    context: android.content.Context,
    spec: ParamSpec,
    value: Any?,
    isAdmin: Boolean,
    seedRandom: Boolean? = null,
    onToggleSeedRandom: (() -> Unit)? = null,
    onRefStateChange: ((ReferenceFieldState) -> Unit)? = null,
    onChange: (Any?) -> Unit,
) {
    when (spec.type) {
        "bool" -> {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        spec.label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                        color = WbColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!isAdmin) {
                        Spacer(Modifier.width(6.dp))
                        WbIconView(WbIcon.Lock, Modifier.size(13.dp), tint = WbColors.InkFaint)
                    }
                }
                Spacer(Modifier.width(10.dp))
                WbSwitch(checked = value == true, onCheckedChange = { onChange(it) }, enabled = isAdmin)
            }
        }

        "select" -> {
            var sheet by remember { mutableStateOf(false) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = isAdmin) { sheet = true }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    spec.label,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = WbColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    (value as? String).orEmpty().ifBlank { "选择…" },
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                Spacer(Modifier.width(6.dp))
                if (!isAdmin) {
                    Box(
                        Modifier.size(24.dp).background(WbColors.Fill, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        WbIconView(WbIcon.Lock, Modifier.size(12.dp), tint = WbColors.InkSoft)
                    }
                    Spacer(Modifier.width(5.dp))
                }
                WbChevron(Modifier.size(16.dp))
            }
            if (sheet && isAdmin) {
                OptionSheet(
                    title = spec.label,
                    options = spec.options,
                    selected = value as? String,
                    onSelect = { onChange(it) },
                    onDismiss = { sheet = false },
                    optionNotes = spec.optionNotes,
                )
            }
        }

        "number" -> {
            if (spec.random && seedRandom != null) {
                val random = seedRandom
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            spec.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = WbColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        WbSegmented(
                            options = listOf("随机", "固定"),
                            selectedIndex = if (random) 0 else 1,
                            onSelect = { index ->
                                val wantRandom = index == 0
                                if (wantRandom != random) onToggleSeedRandom?.invoke()
                            },
                            modifier = Modifier.width(116.dp),
                        )
                    }
                    if (!random) {
                        Spacer(Modifier.height(8.dp))
                        WbTextField(
                            enabled = true,
                            value = formatNumberValue(value, spec.integer),
                            onValueChange = { text -> onChange(filterNumberInput(text, spec.integer)) },
                            label = "",
                            placeholder = "固定种子值",
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (spec.integer) KeyboardType.Number else KeyboardType.Decimal,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        spec.label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                        color = WbColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isAdmin) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            formatNumberValue(value, spec.integer).ifBlank { "—" },
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                            color = WbColors.InkSoft,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 132.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier.size(22.dp).background(WbColors.Fill, RoundedCornerShape(7.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            WbIconView(WbIcon.Lock, Modifier.size(11.dp), tint = WbColors.InkSoft)
                        }
                    } else {
                        Spacer(Modifier.width(8.dp))
                        WbTextField(
                            enabled = true,
                            value = formatNumberValue(value, spec.integer),
                            onValueChange = { text -> onChange(filterNumberInput(text, spec.integer)) },
                            label = "",
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (spec.integer) KeyboardType.Number else KeyboardType.Decimal,
                            ),
                            modifier = Modifier.width(132.dp),
                        )
                    }
                }
            }
        }

        "image" -> ReferenceImageField(api, spec, value, onChange, onRefStateChange)

        else -> WbTextField(
            value = value?.toString().orEmpty(),
            onValueChange = { onChange(it) },
            label = spec.label,
            enabled = isAdmin,
            minLines = if (spec.multiline) 3 else 1,
            maxLines = if (spec.multiline) 8 else 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal data class ReferenceFieldState(
    val uploading: Boolean = false,
    val failed: Boolean = false,
    val hasValue: Boolean = false,
)

@Composable
internal fun ReferenceImageField(
    api: WorkbenchApi,
    spec: ParamSpec,
    value: Any?,
    onChange: (Any?) -> Unit,
    onStateChange: ((ReferenceFieldState) -> Unit)? = null,
) {
    // 受控于表单值：草稿在首帧后才恢复、或切换模板时，参考图文件名都能同步显示。
    val name = (value as? String).orEmpty()
    var uploading by remember { mutableStateOf(false) }
    var uploadProgress by remember { mutableStateOf(0) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var failedPrepared by remember { mutableStateOf<com.nanji.comfyworkbench.data.UploadImage?>(null) }
    var sourceSheet by remember { mutableStateOf(false) }
    var gallerySheet by remember { mutableStateOf(false) }
    var galleryBusyKey by remember { mutableStateOf<String?>(null) }
    var galleryError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun uploadPrepared(prepared: com.nanji.comfyworkbench.data.UploadImage, prefix: String) {
        uploading = true
        uploadError = null
        failedPrepared = null
        scope.launch {
            try {
                val uploaded = api.uploadImage(
                    prepared.bytes,
                    "${prefix}_${System.currentTimeMillis()}.${prepared.extension}",
                    prepared.mime,
                )
                uploadProgress = 100
                onChange(uploaded)
            } catch (e: Exception) {
                failedPrepared = prepared
                uploadError = e.message ?: "上传失败：未知错误"
            } finally {
                uploading = false
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        uploading = true
        uploadError = null
        failedPrepared = null
        galleryError = null
        scope.launch {
            var prepared: com.nanji.comfyworkbench.data.UploadImage? = null
            try {
                prepared = prepareImageForUpload(context, uri)
                val uploaded = api.uploadImage(
                    prepared.bytes,
                    "wb_${System.currentTimeMillis()}.${prepared.extension}",
                    prepared.mime,
                )
                uploadProgress = 100
                onChange(uploaded)
            } catch (e: Exception) {
                failedPrepared = prepared
                uploadError = e.message ?: "上传失败：未知错误"
            } finally {
                uploading = false
            }
        }
    }

    fun useGalleryImage(image: ImageRef) {
        if (uploading) return
        val key = favKey(image)
        uploading = true
        galleryBusyKey = key
        galleryError = null
        uploadError = null
        failedPrepared = null
        scope.launch {
            var prepared: com.nanji.comfyworkbench.data.UploadImage? = null
            try {
                val bytes = api.download(image)
                prepared = prepareImageBytesForUpload(bytes, image.filename)
                val uploaded = api.uploadImage(
                    prepared.bytes,
                    "ref_${System.currentTimeMillis()}.${prepared.extension}",
                    prepared.mime,
                )
                uploadProgress = 100
                onChange(uploaded)
                gallerySheet = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "处理选中的作品失败"
                galleryError = message
                uploadError = message
                failedPrepared = prepared
            } finally {
                uploading = false
                galleryBusyKey = null
            }
        }
    }

    LaunchedEffect(uploading) {
        if (!uploading) return@LaunchedEffect
        uploadProgress = 0
        while (true) {
            kotlinx.coroutines.delay(140)
            uploadProgress = (uploadProgress + 7).coerceAtMost(92)
        }
    }

    val failed = uploadError != null && name.isBlank()
    LaunchedEffect(uploading, failed, name) {
        onStateChange?.invoke(ReferenceFieldState(uploading, failed, name.isNotBlank()))
    }

    val fieldLabel = spec.label.trim()
    Column(Modifier.fillMaxWidth()) {
        if (fieldLabel.isNotEmpty() && fieldLabel != "参考图" && fieldLabel != "图片") {
            Text(
                fieldLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(5.dp))
        }
        when {
            uploading && name.isBlank() -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(15.dp))
                        .background(WbColors.Surface)
                        .border(1.dp, WbColors.Line, RoundedCornerShape(15.dp))
                        .padding(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                        Text(
                            "正在上传参考图…",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.Ink,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${uploadProgress.coerceIn(0, 100)}%",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.Blue,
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
                                .fillMaxWidth(uploadProgress.coerceIn(0, 100) / 100f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(WbColors.Blue),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "已上传 ${uploadProgress.coerceIn(0, 100)}%，请保持页面打开",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkSoft,
                    )
                }
            }
            name.isBlank() && uploadError != null -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(15.dp))
                        .background(WbColors.Surface)
                        .border(1.dp, WbColors.Danger.copy(alpha = 0.4f), RoundedCornerShape(15.dp))
                        .padding(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WbIconView(WbIcon.Info, Modifier.size(18.dp), tint = WbColors.Danger)
                        Column(Modifier.weight(1f)) {
                            Text(
                                "参考图上传失败",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                fontWeight = FontWeight.Bold,
                                color = WbColors.Ink,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                uploadError.orEmpty(),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                color = WbColors.InkSoft,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(9.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val retryable = failedPrepared
                        if (retryable != null) {
                            MiniButton(
                                label = "重试上传",
                                color = WbColors.BlueDeep,
                                background = WbColors.BlueSoft,
                                onClick = { uploadPrepared(retryable, "wb") },
                            )
                        }
                        MiniButton(
                            label = "重新选择",
                            color = WbColors.Ink,
                            background = WbColors.Fill,
                            onClick = {
                                uploadError = null
                                failedPrepared = null
                                sourceSheet = true
                            },
                        )
                    }
                }
            }
            name.isBlank() -> {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(15.dp))
                        .background(WbColors.Surface)
                        .dashedBorder(WbColors.Blue.copy(alpha = 0.42f), 1.dp, 15.dp)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 76.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !uploading, interactionSource = null, indication = null, role = Role.Button) {
                                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            .padding(horizontal = 6.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier.size(34.dp).background(WbColors.BlueSoft, RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                WbIconView(WbIcon.Upload, Modifier.size(18.dp), tint = WbColors.Blue)
                            }
                            Text(
                                "相册上传",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = WbColors.BlueInk,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 76.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !uploading, interactionSource = null, indication = null, role = Role.Button) {
                                galleryError = null
                                uploadError = null
                                gallerySheet = true
                            }
                            .padding(horizontal = 6.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier.size(34.dp).background(WbColors.BlueSoft, RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                WbIconView(WbIcon.Image, Modifier.size(18.dp), tint = WbColors.Blue)
                            }
                            Text(
                                "从作品选择",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = WbColors.BlueInk,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            else -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(15.dp))
                        .background(WbColors.Surface)
                        .border(1.dp, WbColors.Line, RoundedCornerShape(15.dp))
                        .clickable(enabled = !uploading, interactionSource = null, indication = null, role = Role.Button) {
                            sourceSheet = true
                        }
                        .padding(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AuthedImage(
                            api = api,
                            image = ImageRef(name, "", "input"),
                            width = 160,
                            contentDescription = "参考图 $name",
                            modifier = Modifier.size(62.dp).clip(RoundedCornerShape(12.dp)),
                        )
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                name,
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = WbColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (uploading) "上传中…" else "参考图已就绪",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                color = WbColors.InkSoft,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniButton(
                            label = "替换",
                            color = WbColors.BlueDeep,
                            background = WbColors.BlueSoft,
                            onClick = {
                                uploadError = null
                                galleryError = null
                                sourceSheet = true
                            },
                        )
                        MiniButton(
                            label = "移除",
                            color = WbColors.DangerInk,
                            background = WbColors.RedSoft,
                            onClick = {
                                uploadError = null
                                galleryError = null
                                failedPrepared = null
                                onChange("")
                            },
                        )
                    }
                }
            }
        }
    }

    if (sourceSheet) {
        OptionSheet(
            title = "更换参考图",
            options = listOf("相册上传", "从作品选择"),
            selected = null,
            onSelect = { option ->
                sourceSheet = false
                if (option == "从作品选择") {
                    galleryError = null
                    uploadError = null
                    gallerySheet = true
                } else {
                    launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            },
            onDismiss = { sourceSheet = false },
        )
    }

    if (gallerySheet) {
        GalleryImagePickerSheet(
            api = api,
            busyKey = galleryBusyKey,
            error = galleryError,
            onSelect = { image -> useGalleryImage(image) },
            onDismiss = {
                if (!uploading) {
                    gallerySheet = false
                    galleryError = null
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryImagePickerSheet(
    api: WorkbenchApi,
    busyKey: String?,
    error: String?,
    onSelect: (ImageRef) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var runs by remember { mutableStateOf(WorkbenchStore.gallery.orEmpty()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val ticket = WorkbenchStore.beginLoad("form", "gallery")
        loading = true
        runCatching { api.gallery(120) }
            .onSuccess {
                if (WorkbenchStore.acceptLoad(ticket)) {
                    runs = it
                    WorkbenchStore.saveGallery(it, null)
                    loadError = null
                }
            }
            .onFailure { if (runs.isEmpty()) loadError = it.message ?: "读取作品失败" }
        loading = false
    }

    val items = remember(runs) {
        val seen = HashSet<String>()
        runs.flatMap { run -> run.images.map { image -> image to run } }
            .filter { (image, _) -> seen.add(favKey(image)) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                Text(
                    "从作品选择",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = WbColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                if (loading) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                } else if (items.isNotEmpty()) {
                    Text("${items.size} 张", style = MaterialTheme.typography.labelSmall, color = WbColors.InkFaint)
                }
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    color = WbColors.Danger,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            when {
                loading && items.isEmpty() -> {
                    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = WbColors.Blue, strokeWidth = 2.5.dp)
                    }
                }
                items.isEmpty() -> {
                    EmptyState(
                        icon = WbIcon.Image,
                        title = if (loadError != null) "读取作品失败" else "还没有作品",
                        message = loadError ?: "先去创作一张图",
                        modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp),
                    )
                }
                else -> {
                    Spacer(Modifier.height(10.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 96.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 480.dp),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        gridItemsIndexed(items) { _, pair ->
                            val image = pair.first
                            val run = pair.second
                            val key = favKey(image)
                            val busy = busyKey == key
                            Box(
                                Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = busyKey == null) { onSelect(image) },
                            ) {
                                AuthedImage(
                                    api = api,
                                    image = image,
                                    width = 360,
                                    contentDescription = run.templateName.ifBlank { image.filename },
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (busy) {
                                    Box(
                                        Modifier
                                            .matchParentSize()
                                            .background(Color.Black.copy(alpha = 0.35f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            Modifier.size(24.dp),
                                            strokeWidth = 2.5.dp,
                                            color = Color.White,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/* ───────────────────────── 数值参数辅助 ───────────────────────── */

