package com.nanji.comfyworkbench.ui

import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.ParamSpec
import com.nanji.comfyworkbench.data.TemplateInfo
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.XhhExtractResult
import com.nanji.comfyworkbench.data.XhhPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class XhhStep { Input, Loading, Login, Preview, Save }

/**
 * 小黑盒帖子提示词导入（App 端底部弹层）：
 * 输入链接 → 提取 → 需要时登录（扫码 / 手机验证码）→ 预览编辑 → 填入当前工作流 / 存入词库。
 *
 * onFill 为 null 时表示从提示词库进入，只提供「存入词库」。
 */
@Composable
fun XhhImportSheet(
    api: WorkbenchApi,
    isAdmin: Boolean,
    onDismiss: () -> Unit,
    onFill: ((positive: String, negative: String, mode: String) -> Unit)? = null,
    onSaved: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    var step by remember { mutableStateOf(XhhStep.Input) }
    var link by remember { mutableStateOf("") }
    // null = 还没检查完登录状态（不要先显示成「未登录」）
    var loggedIn by remember { mutableStateOf<Boolean?>(null) }
    var statusNonce by remember { mutableStateOf(0) }
    var inputError by remember { mutableStateOf<String?>(null) }

    var loadingUrl by remember { mutableStateOf("") }
    var extracting by remember { mutableStateOf(false) }
    var needLoginAfterExtract by remember { mutableStateOf(false) }
    var loginForce by remember { mutableStateOf(false) }
    var loginKey by remember { mutableStateOf(0) }

    var result by remember { mutableStateOf<XhhExtractResult?>(null) }
    var positiveText by remember { mutableStateOf("") }
    var negativeText by remember { mutableStateOf("") }
    var positiveChecked by remember { mutableStateOf(true) }
    var negativeChecked by remember { mutableStateOf(true) }
    var fillAppend by remember { mutableStateOf(false) }

    var savePositiveChecked by remember { mutableStateOf(true) }
    var saveNegativeChecked by remember { mutableStateOf(true) }
    var savePositiveName by remember { mutableStateOf("") }
    var saveNegativeName by remember { mutableStateOf("") }
    var savePositiveDefault by remember { mutableStateOf("") }
    var saveNegativeDefault by remember { mutableStateOf("") }
    var share by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var savedKinds by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(statusNonce) {
        loggedIn = null
        loggedIn = runCatching { api.xhhStatus() }.getOrDefault(false)
    }

    fun defaultLabel(kind: String, title: String): String {
        val raw = title.trim().ifBlank { "小黑盒帖子" }
        val base = if (raw.length > 32) raw.take(32) + "…" else raw
        return "$base · ${if (kind == "positive") "正向" else "反向"}"
    }

    fun prepareSave() {
        val post = result?.post
        val title = post?.title.orEmpty()
        savePositiveChecked = positiveChecked && positiveText.isNotBlank()
        saveNegativeChecked = negativeChecked && negativeText.isNotBlank()
        savePositiveName = defaultLabel("positive", title)
        saveNegativeName = defaultLabel("negative", title)
        savePositiveDefault = savePositiveName
        saveNegativeDefault = saveNegativeName
        share = false
        saveError = null
        savedKinds = emptySet()
        step = XhhStep.Save
        // 标题生成延迟到真正点「保存」时再做，只浏览识别结果不会唤醒本地 Ollama 占用显存。
    }

    fun startExtract() {
        val raw = link.trim()
        if (raw.isBlank()) {
            inputError = "请粘贴小黑盒帖子链接或分享口令"
            return
        }
        if (extracting) return
        extracting = true
        inputError = null
        saveError = null
        loadingUrl = raw
        step = XhhStep.Loading
        scope.launch {
            try {
                val r = api.xhhExtract(raw)
                positiveText = r.positive
                negativeText = r.negative
                positiveChecked = r.positive.isNotBlank()
                negativeChecked = r.negative.isNotBlank()
                fillAppend = false
                result = r
                if (r.positive.isBlank() && r.negative.isBlank()) {
                    step = XhhStep.Input
                    inputError = "没有识别到提示词，帖子正文可能是图片或没有文字"
                } else {
                    step = XhhStep.Preview
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val apiError = e as? ApiException
                val needLogin = apiError?.errorCode == "need_login" || apiError?.errorCode == "captcha"
                if (needLogin) {
                    inputError = e.message ?: "需要先登录小黑盒"
                    needLoginAfterExtract = true
                    // 提取明确要求登录/验证时，强制走一次新登录，避免已有旧登录态时直接弹回
                    loginForce = true
                    loginKey += 1
                    step = XhhStep.Login
                } else {
                    inputError = e.message ?: "提取失败，请稍后重试"
                    step = XhhStep.Input
                }
            } finally {
                extracting = false
            }
        }
    }

    fun openLogin(autoAfter: Boolean, force: Boolean = false) {
        needLoginAfterExtract = autoAfter
        loginForce = force
        loginKey += 1
        step = XhhStep.Login
    }

    val onLoginDone: () -> Unit = {
        loggedIn = true
        inputError = null
        if (needLoginAfterExtract) {
            needLoginAfterExtract = false
            startExtract()
        } else {
            step = XhhStep.Input
        }
    }

    val hasPositive = result?.positive?.isNotBlank() == true
    val hasNegative = result?.negative?.isNotBlank() == true
    val canFill = (positiveChecked && positiveText.isNotBlank()) || (negativeChecked && negativeText.isNotBlank())
    val canSaveSelection = (savePositiveChecked && positiveText.isNotBlank() && "positive" !in savedKinds) ||
        (saveNegativeChecked && negativeText.isNotBlank() && "negative" !in savedKinds)

    fun saveSelected() {
        if (saving) return
        val jobs = mutableListOf<Triple<String, String, String>>()
        if (savePositiveChecked && "positive" !in savedKinds && positiveText.isNotBlank()) {
            jobs.add(Triple("positive", positiveText.trim(), savePositiveName.trim()))
        }
        if (saveNegativeChecked && "negative" !in savedKinds && negativeText.isNotBlank()) {
            jobs.add(Triple("negative", negativeText.trim(), saveNegativeName.trim()))
        }
        if (jobs.isEmpty()) {
            saveError = "请至少勾选一条提示词"
            return
        }
        val positiveDefaultSnapshot = savePositiveDefault
        val negativeDefaultSnapshot = saveNegativeDefault
        saving = true
        saveError = null
        scope.launch {
            val failures = mutableListOf<String>()
            var savedFragments = 0
            var skippedFragments = 0
            var nextSaved = savedKinds
            for ((kind, text, snapshotName) in jobs) {
                try {
                    val defaultName = if (kind == "positive") positiveDefaultSnapshot else negativeDefaultSnapshot
                    val label = if (snapshotName == defaultName) {
                        val generated = try {
                            api.generatePromptTitle(text, kind).trim()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ""
                        }
                        if (generated.isNotBlank()) {
                            "${generated.take(28)} · ${if (kind == "positive") "正向" else "反向"}"
                        } else {
                            snapshotName
                        }
                    } else {
                        snapshotName
                    }
                    val result = api.createPrompt(
                        text = text,
                        label = label.take(60),
                        kind = kind,
                        template = "小黑盒",
                        shared = if (isAdmin) share else null,
                    )
                    savedFragments += result.saved
                    skippedFragments += result.skipped
                    nextSaved = nextSaved + kind
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val labelText = if (kind == "positive") "正向" else "反向"
                    failures.add("$labelText 保存失败：${e.message ?: "网络错误"}")
                }
            }
            savedKinds = nextSaved
            saving = false
            if (failures.isEmpty()) {
                val msg = when {
                    savedFragments > 0 && skippedFragments > 0 ->
                        "已存入 $savedFragments 条，跳过 $skippedFragments 条重复"
                    savedFragments > 0 -> "已存入提示词库"
                    skippedFragments > 0 -> "提示词库已有，已跳过"
                    else -> "没有新增提示词"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                onSaved()
                onDismiss()
            } else {
                saveError = failures.joinToString("\n")
            }
        }
    }

    BackHandler(enabled = step != XhhStep.Input) {
        when (step) {
            XhhStep.Save -> step = XhhStep.Preview
            XhhStep.Preview -> step = XhhStep.Input
            XhhStep.Login -> {
                needLoginAfterExtract = false
                step = XhhStep.Input
                // 切换账号时可能已清掉旧登录态，回到输入页前重新检查
                if (loginForce) statusNonce += 1
            }
            XhhStep.Loading -> onDismiss()
            else -> onDismiss()
        }
    }

    WbBottomSheet(onDismiss = onDismiss) {
        when (step) {
            XhhStep.Input -> {
                Column(
                    Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp),
                ) {
                    XhhSheetHeader(title = "小黑盒导入", onClose = onDismiss)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "粘贴帖子链接或分享口令",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = WbColors.InkSoft,
                    )
                    Spacer(Modifier.height(12.dp))
                    WbTextField(
                        value = link,
                        onValueChange = { link = it; inputError = null },
                        label = "帖子链接",
                        placeholder = "https://www.xiaoheihe.cn/app/bbs/link/...",
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val status = loggedIn
                        Box(
                            Modifier
                                .size(7.dp)
                                .background(
                                    when (status) {
                                        true -> WbColors.Blue
                                        false -> WbColors.Warn
                                        null -> WbColors.InkFaint
                                    },
                                    CircleShape,
                                ),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            when (status) {
                                true -> "已登录小黑盒"
                                false -> "未登录小黑盒"
                                null -> "正在检查登录状态…"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkSoft,
                            modifier = Modifier.weight(1f),
                        )
                        if (status != null) {
                            Text(
                                if (status) "切换" else "去登录",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = WbColors.Blue,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(interactionSource = null, indication = null) {
                                        // 已登录时点「切换」要强制清掉旧登录态，重新出二维码
                                        openLogin(false, force = status)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                    }
                    inputError?.let { message ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = WbColors.Danger,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    WbButton(
                        onClick = { startExtract() },
                        enabled = link.isNotBlank() && !extracting,
                        filled = true,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 15.dp),
                    ) {
                        WbIconView(WbIcon.Sparkles, Modifier.size(17.dp), tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "提取提示词",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                }
            }

            XhhStep.Loading -> {
                Column(
                    Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .size(62.dp)
                            .background(WbColors.BlueSoft, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp, color = WbColors.Blue)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "正在读取帖子正文…",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.Ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        loadingUrl.replace(Regex("^https?://"), "").take(64),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(18.dp))
                    XhhSkeleton()
                    Spacer(Modifier.height(20.dp))
                }
            }

            XhhStep.Login -> {
                key(loginKey) {
                    XhhLoginPanel(
                        api = api,
                        force = loginForce,
                        onLoggedIn = onLoginDone,
                        onClose = onDismiss,
                    )
                }
            }

            XhhStep.Preview -> {
                val post = result?.post
                val dateText = remember(post?.createdAt) {
                    val ts = post?.createdAt ?: 0L
                    if (ts > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts * 1000)) else ""
                }
                Column(Modifier.fillMaxWidth().imePadding()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 540.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp),
                    ) {
                        XhhSheetHeader(title = "识别结果", onClose = onDismiss)
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .background(WbColors.BlueSoft, RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    (post?.author?.trim()?.take(1).orEmpty().ifBlank { "黑" }),
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = WbColors.Blue,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    post?.title?.trim().orEmpty().ifBlank { "小黑盒帖子" },
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = WbColors.Ink,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    buildString {
                                        append("小黑盒")
                                        if (!post?.author.isNullOrBlank()) append(" · ").append(post?.author)
                                        if (dateText.isNotBlank()) append(" · ").append(dateText)
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    color = WbColors.InkFaint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            IosPill("已识别", WbColors.BlueDeep, WbColors.BlueSoft)
                        }
                        Spacer(Modifier.height(12.dp))
                        if (hasPositive) {
                            XhhResultCard(
                                title = "正向提示词",
                                pill = "正向",
                                pillColor = WbColors.Blue,
                                pillBackground = WbColors.BlueSoft,
                                checked = positiveChecked,
                                onCheckedChange = { positiveChecked = it },
                                value = positiveText,
                                onValueChange = {
                                    positiveText = it
                                    if (!positiveChecked) positiveChecked = true
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (hasNegative) {
                            XhhResultCard(
                                title = "反向提示词",
                                pill = "反向",
                                pillColor = WbColors.WarnInk,
                                pillBackground = WbColors.OrangeSoft,
                                checked = negativeChecked,
                                onCheckedChange = { negativeChecked = it },
                                value = negativeText,
                                onValueChange = {
                                    negativeText = it
                                    if (!negativeChecked) negativeChecked = true
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (onFill != null) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "填入方式",
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                    color = WbColors.InkSoft,
                                    modifier = Modifier.weight(1f),
                                )
                                WbSegmented(
                                    options = listOf("替换", "追加"),
                                    selectedIndex = if (fillAppend) 1 else 0,
                                    onSelect = { fillAppend = it == 1 },
                                    modifier = Modifier.width(132.dp),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onFill != null) {
                            WbButton(
                                onClick = { prepareSave() },
                                enabled = canFill,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 14.dp),
                            ) {
                                Text(
                                    "存入词库",
                                    color = WbColors.Ink,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                )
                            }
                            WbButton(
                                onClick = {
                                    val p = if (positiveChecked) positiveText.trim() else ""
                                    val n = if (negativeChecked) negativeText.trim() else ""
                                    onFill(p, n, if (fillAppend) "append" else "replace")
                                },
                                enabled = canFill,
                                filled = true,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 14.dp),
                            ) {
                                Text(
                                    "填入工作流",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                )
                            }
                        } else {
                            WbButton(
                                onClick = { prepareSave() },
                                enabled = canFill,
                                filled = true,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 14.dp),
                            ) {
                                Text(
                                    "存入词库",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
            }

            XhhStep.Save -> {
                val post = result?.post
                Column(Modifier.fillMaxWidth().imePadding()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 540.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp),
                    ) {
                        XhhSheetHeader(title = "存入提示词库", onClose = onDismiss)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "来源：小黑盒 · ${post?.title?.trim().orEmpty().ifBlank { "帖子" }}",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = WbColors.InkSoft,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(12.dp))
                        if (hasPositive) {
                            XhhSaveRow(
                                pill = "正向",
                                pillColor = WbColors.Blue,
                                pillBackground = WbColors.BlueSoft,
                                checked = savePositiveChecked && "positive" !in savedKinds,
                                enabled = "positive" !in savedKinds,
                                onCheckedChange = { savePositiveChecked = it; saveError = null },
                                name = savePositiveName,
                                onNameChange = { savePositiveName = it; saveError = null },
                                preview = positiveText,
                                saved = "positive" in savedKinds,
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (hasNegative) {
                            XhhSaveRow(
                                pill = "反向",
                                pillColor = WbColors.WarnInk,
                                pillBackground = WbColors.OrangeSoft,
                                checked = saveNegativeChecked && "negative" !in savedKinds,
                                enabled = "negative" !in savedKinds,
                                onCheckedChange = { saveNegativeChecked = it; saveError = null },
                                name = saveNegativeName,
                                onNameChange = { saveNegativeName = it; saveError = null },
                                preview = negativeText,
                                saved = "negative" in savedKinds,
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (isAdmin) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(WbColors.Surface, RoundedCornerShape(16.dp))
                                    .border(1.dp, WbColors.Line, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 13.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "共享给所有账号",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                        fontWeight = FontWeight.SemiBold,
                                        color = WbColors.Ink,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "所有账号可见，不可修改",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        color = WbColors.InkFaint,
                                    )
                                }
                                WbSwitch(checked = share, onCheckedChange = { share = it })
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        saveError?.let { message ->
                            Spacer(Modifier.height(2.dp))
                            Text(
                                message,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                color = WbColors.Danger,
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WbButton(
                            onClick = { step = XhhStep.Preview },
                            enabled = !saving,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 14.dp),
                        ) {
                            Text(
                                "返回",
                                color = WbColors.Ink,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                        }
                        WbButton(
                            onClick = { saveSelected() },
                            enabled = !saving && canSaveSelection,
                            filled = true,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 14.dp),
                        ) {
                            if (saving) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(7.dp))
                            }
                            Text(
                                if (saving) "正在保存…" else "保存",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun XhhLoginSheet(
    api: WorkbenchApi,
    force: Boolean = false,
    onLoggedIn: () -> Unit,
    onDismiss: () -> Unit,
) {
    WbBottomSheet(onDismiss = onDismiss) {
        XhhLoginPanel(
            api = api,
            force = force,
            onLoggedIn = onLoggedIn,
            onClose = onDismiss,
        )
    }
}

/** 小黑盒推荐流帖子详情：打开后自动识别正向/反向提示词，可编辑并存入词库。 */
@Composable
fun XhhPostExtractSheet(
    api: WorkbenchApi,
    post: XhhPost,
    isAdmin: Boolean,
    templates: List<TemplateInfo> = emptyList(),
    onOpenTemplate: ((String, String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSaved: () -> Unit = {},
    onNeedLogin: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = LocalClipboardManager.current
    var loading by remember(post.id) { mutableStateOf(true) }
    var error by remember(post.id) { mutableStateOf<String?>(null) }
    var result by remember(post.id) { mutableStateOf<XhhExtractResult?>(null) }
    var positiveText by remember(post.id) { mutableStateOf("") }
    var negativeText by remember(post.id) { mutableStateOf("") }
    var positiveChecked by remember(post.id) { mutableStateOf(true) }
    var negativeChecked by remember(post.id) { mutableStateOf(true) }
    var saving by remember(post.id) { mutableStateOf(false) }
    var saveError by remember(post.id) { mutableStateOf<String?>(null) }
    var pickModel by remember(post.id) { mutableStateOf(false) }
    var openingModel by remember(post.id) { mutableStateOf(false) }

    fun extract() {
        if (loading && result != null) return
        loading = true
        error = null
        saveError = null
        scope.launch {
            try {
                val r = api.xhhExtract(post.url)
                result = r
                positiveText = r.positive
                negativeText = r.negative
                positiveChecked = r.positive.isNotBlank()
                negativeChecked = r.negative.isNotBlank()
                // 不在识别后预生成标题：仅浏览结果不应唤醒本地 Ollama 占用显存。
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = (e as? ApiException)?.errorCode
                if (code == "need_login" || code == "captcha") {
                    onDismiss()
                    onNeedLogin()
                    return@launch
                }
                error = e.message ?: "识别失败，请稍后重试"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(post.id) { extract() }

    val hasPositive = result?.positive?.isNotBlank() == true
    val hasNegative = result?.negative?.isNotBlank() == true
    val canSave = (positiveChecked && positiveText.isNotBlank()) ||
        (negativeChecked && negativeText.isNotBlank())

    fun saveSelected() {
        if (saving || !canSave) return
        val jobs = mutableListOf<Pair<String, String>>()
        if (positiveChecked && positiveText.isNotBlank()) jobs.add("positive" to positiveText.trim())
        if (negativeChecked && negativeText.isNotBlank()) jobs.add("negative" to negativeText.trim())
        if (jobs.isEmpty()) return
        val fallbackTitle = post.title.trim().ifBlank { "小黑盒帖子" }.take(28)
        saving = true
        saveError = null
        scope.launch {
            val failures = mutableListOf<String>()
            var savedFragments = 0
            var skippedFragments = 0
            for ((kind, text) in jobs) {
                val kindLabel = if (kind == "positive") "正向" else "反向"
                try {
                    // 真正保存时才让本地模型生成标题；失败或取消则回退到帖子标题。
                    val generated = try {
                        api.generatePromptTitle(text, kind).trim()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ""
                    }
                    val base = generated.takeIf { it.isNotBlank() } ?: fallbackTitle
                    val result = api.createPrompt(
                        text = text,
                        label = "${base.take(28)} · $kindLabel".take(60),
                        kind = kind,
                        template = "小黑盒",
                        shared = null,
                    )
                    savedFragments += result.saved
                    skippedFragments += result.skipped
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures.add("$kindLabel 保存失败：${e.message ?: "网络错误"}")
                }
            }
            saving = false
            if (failures.isEmpty()) {
                val msg = when {
                    savedFragments > 0 && skippedFragments > 0 ->
                        "已存入 $savedFragments 条，跳过 $skippedFragments 条重复"
                    savedFragments > 0 -> "已存入提示词库"
                    skippedFragments > 0 -> "提示词库已有，已跳过"
                    else -> "没有新增提示词"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                onSaved()
                onDismiss()
            } else {
                saveError = failures.joinToString("\n").ifBlank { "保存失败" }
            }
        }
    }

    fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    fun openInTemplate(info: TemplateInfo) {
        if (openingModel) return
        pickModel = false
        if (onOpenTemplate == null) return
        openingModel = true
        scope.launch {
            try {
                val detail = api.template(info.id)
                val positiveSpec = detail.params.firstOrNull { it.type == "text" && !isXhhNegativeSpec(it) }
                val negativeSpec = detail.params.firstOrNull { it.type == "text" && isXhhNegativeSpec(it) }
                if (positiveSpec == null && negativeSpec == null) {
                    toast("这个工作流没有提示词输入框")
                    return@launch
                }
                val draftValues = mutableMapOf<String, Any?>()
                if (positiveSpec != null && positiveChecked && positiveText.isNotBlank()) {
                    draftValues[positiveSpec.key] = positiveText.trim()
                }
                if (negativeSpec != null && negativeChecked && negativeText.isNotBlank()) {
                    draftValues[negativeSpec.key] = negativeText.trim()
                }
                if (draftValues.isEmpty()) {
                    toast("没有可填入的提示词")
                    return@launch
                }
                WorkbenchStore.saveDraft(
                    templateId = info.id,
                    values = draftValues,
                    randomSeeds = emptyMap(),
                    batch = 1,
                    pro = false,
                )
                onDismiss()
                onOpenTemplate.invoke(info.id, info.name)
                toast("已带入提示词")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("打开工作流失败：${e.message ?: "网络错误"}")
            } finally {
                openingModel = false
            }
        }
    }

    WbBottomSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                XhhSheetHeader(title = "识别结果", onClose = onDismiss)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .background(WbColors.BlueSoft, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            post.author.trim().take(1).ifBlank { "黑" },
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.Blue,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            post.title.trim().ifBlank { "小黑盒帖子" },
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp),
                            fontWeight = FontWeight.Bold,
                            color = WbColors.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            buildString {
                                append("小黑盒")
                                if (post.author.isNotBlank()) append(" · ").append(post.author)
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (post.topics.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        post.topics.take(6).forEach { topic ->
                            IosPill(topic, WbColors.BlueDeep, WbColors.BlueSoft)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                when {
                    loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "正在读取帖子并识别提示词…",
                                style = MaterialTheme.typography.bodySmall,
                                color = WbColors.InkSoft,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        XhhSkeleton()
                        Spacer(Modifier.height(12.dp))
                    }
                    error != null -> {
                        Text(
                            error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = WbColors.Danger,
                        )
                        Spacer(Modifier.height(10.dp))
                        WbButton(
                            onClick = { extract() },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("重试", color = WbColors.Ink, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    result != null -> {
                        if (hasPositive) {
                            XhhResultCard(
                                title = "正向提示词",
                                pill = "正向",
                                pillColor = WbColors.Blue,
                                pillBackground = WbColors.BlueSoft,
                                checked = positiveChecked,
                                onCheckedChange = { positiveChecked = it },
                                value = positiveText,
                                onValueChange = {
                                    positiveText = it
                                    if (!positiveChecked) positiveChecked = true
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (hasNegative) {
                            XhhResultCard(
                                title = "反向提示词",
                                pill = "反向",
                                pillColor = WbColors.WarnInk,
                                pillBackground = WbColors.OrangeSoft,
                                checked = negativeChecked,
                                onCheckedChange = { negativeChecked = it },
                                value = negativeText,
                                onValueChange = {
                                    negativeText = it
                                    if (!negativeChecked) negativeChecked = true
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (!hasPositive && !hasNegative) {
                            Text(
                                "这篇帖子没有识别到正向或反向提示词（可能提示词在图片里或正文没有文字）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = WbColors.InkSoft,
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (hasPositive || hasNegative) {
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (hasPositive) {
                                    MiniButton(
                                        label = "复制正向",
                                        color = WbColors.BlueDeep,
                                        background = WbColors.BlueSoft,
                                        onClick = {
                                            if (positiveText.isBlank()) {
                                                toast("这篇帖子没有正向提示词")
                                            } else {
                                                clipboard.setText(AnnotatedString(positiveText.trim()))
                                                toast("已复制正向提示词")
                                            }
                                        },
                                    )
                                }
                                if (hasNegative) {
                                    MiniButton(
                                        label = "复制反向",
                                        color = WbColors.InkSoft,
                                        background = WbColors.Fill,
                                        onClick = {
                                            if (negativeText.isBlank()) {
                                                toast("这篇帖子没有反向提示词")
                                            } else {
                                                clipboard.setText(AnnotatedString(negativeText.trim()))
                                                toast("已复制反向提示词")
                                            }
                                        },
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        saveError?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = WbColors.Danger)
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
            val canGenerate = onOpenTemplate != null && templates.any { it.hasText }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WbButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(if (canGenerate) 0.72f else 1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
                ) {
                    Text("关闭", color = WbColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                WbButton(
                    onClick = { saveSelected() },
                    enabled = result != null && canSave && !saving && !loading,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        if (saving) "保存中…" else "存词库",
                        color = if (result != null && canSave && !loading) WbColors.BlueDeep else WbColors.InkFaint,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                }
                if (canGenerate) {
                    WbButton(
                        onClick = {
                            if (templates.count { it.hasText } == 1) {
                                openInTemplate(templates.first { it.hasText })
                            } else {
                                pickModel = true
                            }
                        },
                        enabled = result != null && canSave && !saving && !loading && !openingModel,
                        filled = true,
                        modifier = Modifier.weight(1.1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
                    ) {
                        if (openingModel) {
                            CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            WbIconView(WbIcon.Sparkles, Modifier.size(15.dp), tint = Color.White)
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (openingModel) "打开中…" else "去生成",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
    if (pickModel) {
        OptionSheet(
            title = "选择要填入的工作流",
            options = templates.filter { it.hasText }.map { it.name },
            selected = null,
            onSelect = { name ->
                val info = templates.firstOrNull { it.name == name && it.hasText }
                pickModel = false
                if (info != null) openInTemplate(info)
            },
            onDismiss = { pickModel = false },
        )
    }
}

private fun isXhhNegativeSpec(spec: ParamSpec): Boolean =
    spec.key.contains("negative", ignoreCase = true) ||
        spec.label.contains("负面") ||
        spec.label.contains("反向")

@Composable
private fun XhhSheetHeader(title: String, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
            fontWeight = FontWeight.Bold,
            color = WbColors.Ink,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(WbColors.FillStrong)
                .clickable(interactionSource = null, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(WbIcon.Close, Modifier.size(18.dp), tint = WbColors.InkSoft)
        }
    }
}

@Composable
private fun XhhResultCard(
    title: String,
    pill: String,
    pillColor: Color,
    pillBackground: Color,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .background(WbColors.Surface, shape)
            .border(1.dp, WbColors.Line, shape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WbCheckbox(checked = checked, onCheckedChange = onCheckedChange)
            Spacer(Modifier.width(8.dp))
            Text(
                title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                modifier = Modifier.weight(1f),
            )
            IosPill(pill, pillColor, pillBackground)
        }
        Spacer(Modifier.height(8.dp))
        WbTextField(
            value = value,
            onValueChange = onValueChange,
            label = "",
            placeholder = if (title.startsWith("反向")) "不想出现的画面…" else "描述你想要的画面…",
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "可以直接修改",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkFaint,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${value.length} / 2000",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = WbColors.InkFaint,
            )
        }
    }
}

@Composable
private fun XhhSaveRow(
    pill: String,
    pillColor: Color,
    pillBackground: Color,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    name: String,
    onNameChange: (String) -> Unit,
    preview: String,
    saved: Boolean,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .background(WbColors.Surface, shape)
            .border(1.dp, WbColors.Line, shape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WbCheckbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
            Spacer(Modifier.width(8.dp))
            IosPill(pill, pillColor, pillBackground)
            Spacer(Modifier.width(8.dp))
            WbTextField(
                value = name,
                onValueChange = onNameChange,
                label = "",
                placeholder = "名称（可选）",
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            if (saved) {
                Spacer(Modifier.width(6.dp))
                IosPill("已保存", WbColors.Blue, WbColors.BlueSoft)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            preview.replace("\n", " "),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = WbColors.InkSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun XhhSkeleton() {
    val transition = rememberInfiniteTransition(label = "xhh-skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.82f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "xhh-skeleton-alpha",
    )
    Column(Modifier.fillMaxWidth()) {
        listOf(1f, 0.86f, 0.64f).forEach { fraction ->
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(12.dp)
                    .background(WbColors.FillStrong.copy(alpha = alpha), RoundedCornerShape(6.dp)),
            )
            Spacer(Modifier.height(9.dp))
        }
    }
}

@Composable
private fun XhhLoginPanel(
    api: WorkbenchApi,
    force: Boolean,
    onLoggedIn: () -> Unit,
    onClose: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) } // 0 扫码 / 1 手机验证码

    // 扫码状态
    var qrImage by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var qrStatus by remember { mutableStateOf("loading") }
    var qrError by remember { mutableStateOf<String?>(null) }
    var qrNonce by remember { mutableStateOf(0) }
    var qrId by remember { mutableStateOf("") }
    val xhhForeground = rememberAppForeground()

    // 手机验证码状态
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var countdown by remember { mutableStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var phoneError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tab, qrNonce) {
        if (tab != 0) return@LaunchedEffect
        qrStatus = "loading"
        qrError = null
        qrImage = null
        qrId = ""
        val start = try {
            api.xhhQrStart(force = force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            qrStatus = "error"
            qrError = e.message ?: "获取二维码失败"
            return@LaunchedEffect
        }
        if (start.loggedIn) {
            qrStatus = "confirmed"
            onLoggedIn()
            return@LaunchedEffect
        }
        val bitmap = decodeDataUrl(start.image)
        if (bitmap == null || start.qrId.isBlank()) {
            qrStatus = "error"
            qrError = "获取二维码失败，请刷新重试"
            return@LaunchedEffect
        }
        qrImage = bitmap
        qrId = start.qrId
        qrStatus = "waiting"
        var scanned = false
        var pollErrors = 0
        while (true) {
            if (!xhhForeground.value) {
                pollErrors = 0
                delay(2000)
                continue
            }
            delay(1200)
            val poll = try {
                api.xhhQrPoll(qrId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 偶发网络抖动重试，但连续失败要给出错误态，不能永远停在等待二维码。
                pollErrors += 1
                if (pollErrors >= 5) {
                    qrStatus = "error"
                    qrError = "网络错误，无法确认扫码状态，请刷新重试"
                    return@LaunchedEffect
                }
                continue
            }
            pollErrors = 0
            when (poll.status) {
                "waiting" -> if (!scanned) qrStatus = "waiting"
                "scanned" -> {
                    scanned = true
                    qrStatus = "scanned"
                }
                "confirmed" -> {
                    qrStatus = "confirmed"
                    onLoggedIn()
                    return@LaunchedEffect
                }
                "expired", "cancelled" -> {
                    qrStatus = "expired"
                    return@LaunchedEffect
                }
                "error" -> {
                    qrStatus = "error"
                    qrError = poll.error.ifBlank { "二维码加载失败，请刷新重试" }
                    return@LaunchedEffect
                }
            }
        }
    }

    LaunchedEffect(countdown) {
        if (countdown > 0) {
            delay(1000)
            countdown -= 1
        }
    }

    fun sendCode() {
        val digits = phone.trim()
        if (digits.length != 11 || !digits.startsWith("1")) {
            phoneError = "请输入正确的手机号"
            return
        }
        if (sending || countdown > 0) return
        sending = true
        phoneError = null
        scope.launch {
            try {
                val remain = api.xhhSendCode(digits, force = force)
                countdown = remain.coerceAtLeast(1)
                Toast.makeText(context, "验证码已发送", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phoneError = e.message ?: "验证码发送失败"
            } finally {
                sending = false
            }
        }
    }

    fun loginWithCode() {
        val digits = phone.trim()
        val verify = code.trim()
        if (digits.length != 11 || !digits.startsWith("1")) {
            phoneError = "请输入正确的手机号"
            return
        }
        if (verify.isBlank()) {
            phoneError = "请输入验证码"
            return
        }
        if (signingIn) return
        signingIn = true
        phoneError = null
        scope.launch {
            try {
                val ok = api.xhhLoginCode(digits, verify, force = force)
                if (ok) {
                    onLoggedIn()
                } else {
                    phoneError = "验证码登录失败，请重试"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phoneError = e.message ?: "验证码登录失败"
            } finally {
                signingIn = false
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp),
    ) {
        XhhSheetHeader(title = "登录小黑盒", onClose = onClose)
        Spacer(Modifier.height(6.dp))
        Text(
            if (force) "登录新账号将替换当前小黑盒登录" else "登录一次后长期有效",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = WbColors.InkSoft,
        )
        Spacer(Modifier.height(12.dp))
        WbSegmented(
            options = listOf("扫码登录", "手机验证码"),
            selectedIndex = tab,
            onSelect = { tab = it; phoneError = null },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))
        if (tab == 0) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(206.dp)
                        .background(Color.White, RoundedCornerShape(20.dp))
                        .border(1.dp, WbColors.Line, RoundedCornerShape(20.dp))
                        .padding(8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = qrImage
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "小黑盒登录二维码",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(188.dp),
                        )
                    } else if (qrStatus == "error") {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "二维码加载失败",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                color = WbColors.InkSoft,
                            )
                            Spacer(Modifier.height(8.dp))
                            MiniButton("刷新", onClick = { qrNonce += 1 })
                        }
                    } else {
                        CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp, color = WbColors.Blue)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "打开小黑盒 App 扫一扫",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                )
                Spacer(Modifier.height(8.dp))
                when (qrStatus) {
                    "loading" -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                        Spacer(Modifier.width(7.dp))
                        Text("正在获取二维码…", style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp), color = WbColors.InkFaint)
                    }
                    "waiting" -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                        Spacer(Modifier.width(7.dp))
                        Text("等待扫码登录…", style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp), color = WbColors.InkFaint)
                    }
                    "scanned" -> Text(
                        "扫描成功，请在手机上确认",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = WbColors.Blue,
                    )
                    "expired" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "二维码已失效",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkSoft,
                        )
                        Spacer(Modifier.height(6.dp))
                        MiniButton("刷新二维码", onClick = { qrNonce += 1 })
                    }
                    "error" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            qrError ?: "二维码加载失败",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.Danger,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        MiniButton("刷新二维码", onClick = { qrNonce += 1 })
                    }
                    else -> Unit
                }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "+86",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = WbColors.InkSoft,
                    )
                    Spacer(Modifier.width(8.dp))
                    WbTextField(
                        value = phone,
                        onValueChange = { phone = it.filter { ch -> ch.isDigit() }.take(11); phoneError = null },
                        label = "",
                        placeholder = "请输入手机号",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(9.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WbTextField(
                        value = code,
                        onValueChange = { code = it.filter { ch -> ch.isDigit() }.take(6); phoneError = null },
                        label = "",
                        placeholder = "请输入验证码",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    WbButton(
                        onClick = { sendCode() },
                        enabled = !sending && countdown == 0 && phone.length == 11,
                        modifier = Modifier.width(108.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
                    ) {
                        Text(
                            when {
                                countdown > 0 -> "${countdown}s"
                                sending -> "发送中"
                                else -> "获取验证码"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = if (!sending && countdown == 0 && phone.length == 11) WbColors.BlueDeep else WbColors.InkFaint,
                            maxLines = 1,
                        )
                    }
                }
                phoneError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = WbColors.Danger,
                    )
                }
                Spacer(Modifier.height(14.dp))
                WbButton(
                    onClick = { loginWithCode() },
                    enabled = !signingIn && phone.length == 11 && code.isNotBlank(),
                    filled = true,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 15.dp),
                ) {
                    if (signingIn) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        if (signingIn) "正在登录…" else "登录",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

private fun decodeDataUrl(dataUrl: String): androidx.compose.ui.graphics.ImageBitmap? {
    // 服务端返回的二维码 data URL 也要限长/限像素，防止畸形图片头让 BitmapFactory 分配巨量内存
    if (dataUrl.length > 2 * 1024 * 1024) return null
    val comma = dataUrl.indexOf(',')
    if (comma <= 0) return null
    val base64 = dataUrl.substring(comma + 1)
    return try {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        if (bytes.isEmpty() || bytes.size > 2 * 1024 * 1024) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth > 4096 || bounds.outHeight > 4096) return null
        if (bounds.outWidth.toLong() * bounds.outHeight.toLong() > 8L * 1024 * 1024) return null
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}
