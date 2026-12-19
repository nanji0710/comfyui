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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.prepareImageForUpload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 图片反推 + 自动扩写底部弹层：
 * 选图 → 上传 input → WD14 识别英文标签 → 自动交给本机 Ollama（本机模型）扩写 →
 * 输出框直接显示可编辑的自然语言提示词，可一键复制。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReverseTagSheet(
    api: WorkbenchApi,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var expandError by remember { mutableStateOf<String?>(null) }
    var rawTags by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var hasImage by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        error = null
        expandError = null
        rawTags = ""
        output = ""
        status = "上传图片…"
        scope.launch {
            try {
                val prepared = prepareImageForUpload(context, uri)
                preview = runCatching {
                    BitmapFactory.decodeByteArray(prepared.bytes, 0, prepared.bytes.size)?.asImageBitmap()
                }.getOrNull()
                hasImage = true
                val uploaded = api.uploadImage(
                    prepared.bytes,
                    "wd14_${System.currentTimeMillis()}.${prepared.extension}",
                    prepared.mime,
                )
                status = "正在识别图片标签…"
                val tags = api.reverseTag(uploaded).trim()
                rawTags = tags
                if (tags.isBlank()) {
                    error = "没有识别出标签，可以换一张图再试"
                    return@launch
                }
                status = "正在扩写提示词…"
                try {
                    output = api.expandPrompt(tags)
                    expandError = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    expandError = e.message ?: "扩写失败：未知错误"
                    output = tags
                }
                status = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = ""
                error = e.message ?: "反推失败：未知错误"
            } finally {
                busy = false
            }
        }
    }

    fun retryExpand() {
        val tags = rawTags.trim()
        if (tags.isBlank() || busy) return
        busy = true
        expandError = null
        status = "正在扩写提示词…"
        scope.launch {
            try {
                output = api.expandPrompt(tags)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                expandError = e.message ?: "扩写失败：未知错误"
                if (output.isBlank()) output = tags
            } finally {
                busy = false
                status = ""
            }
        }
    }

    BackHandler(enabled = true) { if (!busy) onDismiss() }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
        containerColor = Color(0xFFF8F8FB),
        scrimColor = Color(0x61101218),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(Color(0xFFC7C7CC)))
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
                Column(Modifier.weight(1f)) {
                    Text(
                        "图片反推",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = GlassColors.Ink,
                    )
                    Text(
                        "WD14 识别标签 · 本机大模型自动扩写",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = GlassColors.InkFaint,
                    )
                }
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFEDEDF3))
                        .clickable(enabled = !busy, interactionSource = null, indication = null) { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    GlassIconView(GlassIcon.Close, Modifier.size(16.dp), tint = GlassColors.InkSoft)
                }
            }
            Spacer(Modifier.height(14.dp))

            if (preview != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFFEDEDF3)),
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

            GlassButton(
                onClick = {
                    if (!busy) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                enabled = !busy,
                filled = !hasImage,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        status.ifBlank { "处理中…" },
                        color = if (!hasImage) Color.White else GlassColors.BlueDeep,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                } else {
                    GlassIconView(GlassIcon.Image, Modifier.size(16.dp), tint = if (!hasImage) Color.White else GlassColors.BlueDeep)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (hasImage) "重新选图" else "选择图片",
                        color = if (!hasImage) Color.White else GlassColors.BlueDeep,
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
                    color = GlassColors.Danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (output.isNotBlank() || (hasImage && !busy && rawTags.isNotBlank())) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "反推提示词（可编辑）",
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF383840),
                )
                Spacer(Modifier.height(6.dp))
                GlassTextField(
                    value = output,
                    onValueChange = { output = it },
                    label = "",
                    placeholder = "自动识别并扩写后的提示词会显示在这里",
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (expandError == null) {
                        "${output.length} 字符 · AI 扩写提示词，可直接粘贴到 示例文生图模型 / 示例模型正向提示词"
                    } else {
                        "${output.length} 字符 · 当前显示原始标签（扩写失败），可编辑或重试"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = GlassColors.InkFaint,
                )
                expandError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "扩写失败：$message",
                        style = MaterialTheme.typography.bodySmall,
                        color = GlassColors.Danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    GlassButton(
                        onClick = { retryExpand() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 10.dp),
                    ) {
                        GlassIconView(GlassIcon.Refresh, Modifier.size(15.dp), tint = GlassColors.BlueDeep)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "重试扩写",
                            color = GlassColors.BlueDeep,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassButton(
                        onClick = { if (!busy) onDismiss() },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 12.dp),
                    ) {
                        Text("关闭", color = GlassColors.InkSoft, style = MaterialTheme.typography.labelLarge)
                    }
                    GlassButton(
                        onClick = {
                            if (output.isNotBlank()) {
                                clipboard.setText(AnnotatedString(output))
                                Toast.makeText(context, "已复制提示词", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = output.isNotBlank() && !busy,
                        filled = true,
                        modifier = Modifier.weight(1.5f),
                        contentPadding = PaddingValues(vertical = 12.dp),
                    ) {
                        GlassIconView(GlassIcon.Copy, Modifier.size(15.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "复制提示词",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "流程：选图 → WD14 识别英文标签 → 本机 Ollama 大模型自动扩写 → 输出可用的中文自然语言提示词。",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = GlassColors.InkFaint,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            )
        }
    }
}
