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

private const val MAX_POLL_MS = 30 * 60_000L

private enum class FormView { Form, Generating }

/**
 * 模板参数 + 生成流程（方案 B）：
 *  - 参数页：白色分组卡、普通/专业分段、紫色词库入口、蓝色分段生成条；
 *  - 提交后进入可恢复的生成页：运行中渐变主视觉 + 步骤 + 取消/队列；
 *  - 完成后展示结果网格、提示词摘要、继续调整/查看作品；
 *  - 取消/失败保留参数，可一键重新生成。
 */
@Composable
internal fun TemplateFormScreen(
    api: WorkbenchApi,
    template: TemplateDetail,
    isAdmin: Boolean,
    onBack: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenCreate: () -> Unit = {},
) {
    val values = remember(template.id) { mutableStateMapOf<String, Any?>() }
    val randomSeeds = remember(template.id) { mutableStateMapOf<String, Boolean>() }
    val restored = remember(template.id) { WorkbenchStore.activeRun(template.id) }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableStateOf<RunInfo?>(null) }
    // 恢复上次生成：先留在表单页并向服务端确认任务状态，确认仍在排队/运行才进入生成页。
    // 这样任务已经结束/记录不存在时不会闪进「生成任务」页，更不会对已完成任务点取消报「任务不存在」。
    var checking by remember(template.id) { mutableStateOf(restored != null) }
    var busy by remember(template.id) { mutableStateOf(false) }
    var currentRunId by remember(template.id) { mutableStateOf<String?>(null) }
    var startedAt by remember(template.id) { mutableStateOf(0L) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var batch by remember { mutableStateOf(1) }
    var pro by remember { mutableStateOf(false) }
    var picker by remember(template.id) { mutableStateOf<ParamSpec?>(null) }
    var drawingField by remember(template.id) { mutableStateOf<String?>(null) }
    val lastDrawnPrompts = remember(template.id) { mutableStateMapOf<String, String>() }
    // 正向抽卡：可用自动主题（词库划分）或自己保存的搭配主题；空字符串 = 随机。
    var packs by remember(template.id) { mutableStateOf<List<PromptPack>>(emptyList()) }
    var libraryThemes by remember(template.id) { mutableStateOf<List<PromptThemeOption>>(emptyList()) }
    var packCatalogSerial by remember(template.id) { mutableStateOf(0) }
    var selectedChoice by remember(template.id) { mutableStateOf("") }
    var themeSheetSpec by remember(template.id) { mutableStateOf<ParamSpec?>(null) }
    var savePackSpec by remember(template.id) { mutableStateOf<ParamSpec?>(null) }
    var noPacksSpec by remember(template.id) { mutableStateOf<ParamSpec?>(null) }
    var showPackManager by remember(template.id) { mutableStateOf(false) }
    var packSaving by remember(template.id) { mutableStateOf(false) }
    var packSaveError by remember(template.id) { mutableStateOf<String?>(null) }
    val lastDrawnPartTexts = remember(template.id) { mutableStateMapOf<String, List<String>>() }
    var showPromotionPrompt by remember(template.id) { mutableStateOf(false) }
    var showCancelConfirm by remember(template.id) { mutableStateOf(false) }
    // 草稿只在“尚未提交的表单编辑”阶段保存：生成提交后清空并暂停保存，
    // 避免完成/取消/回填后再把旧提示词写回草稿，导致下次进入表单提示词一直留在框里。
    var draftSuspended by remember(template.id) { mutableStateOf(restored != null) }
    var viewMode by remember(template.id) { mutableStateOf(FormView.Form) }
    // 只有从本页表单主动进入生成页时才把「返回」当回表单；从任务页直接查看进度时返回应回到任务页。
    var enteredGeneratingFromForm by remember(template.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val listState = rememberLazyListState()

    // 生成中状态/进度全部来自共享 RunMonitor；只在终态时拉一次完整详情拿结果图/错误信息。
    var liveRun by remember(template.id) { mutableStateOf<QueueRun?>(null) }
    val liveRunId = currentRunId ?: restored?.runId
    LaunchedEffect(liveRunId) {
        val id = liveRunId
        if (id.isNullOrBlank()) {
            liveRun = null
            return@LaunchedEffect
        }
        RunMonitor.state.collect { snapshot ->
            val next = snapshot?.runs?.firstOrNull { it.id == id }
            if (liveRun != next) liveRun = next
        }
    }
    DisposableEffect(Unit) {
        RunMonitor.watch("template")
        onDispose { RunMonitor.unwatch("template") }
    }

    fun isNegative(spec: ParamSpec): Boolean =
        spec.key.contains("negative", true) || spec.label.contains("负面") || spec.label.contains("反向")

    val prompts = template.params.filter { it.type == "text" && !isNegative(it) }
    val negatives = template.params.filter { it.type == "text" && isNegative(it) }
    val choices = template.params.filter { it.type == "select" }
    val images = template.params.filter { it.type == "image" }
    val extras = template.params.filter {
        it.type != "text" && it.type != "select" && it.type != "image"
    }

    fun promptFrom(source: (String) -> String): String {
        for (spec in prompts + negatives) {
            val text = source(spec.key)
            if (text.isNotBlank()) return text
        }
        return ""
    }

    /** 当前提示词：优先用表单里的输入，没有就从服务端任务参数里恢复（从任务页查看时）。 */
    fun promptTextNow(): String =
        promptFrom { values[it]?.toString().orEmpty() }
            .ifBlank { promptFrom { run?.params?.get(it)?.toString().orEmpty() } }

    fun hydratePromptValues(params: Map<String, Any?>?) {
        if (params == null) return
        template.params.forEach { spec ->
            if (spec.type == "text") {
                val incoming = params[spec.key]?.toString().orEmpty()
                if (incoming.isNotBlank() && values[spec.key]?.toString().isNullOrBlank()) {
                    values[spec.key] = incoming
                }
            }
        }
    }

    fun showGeneratingFromForm() {
        enteredGeneratingFromForm = true
        viewMode = FormView.Generating
    }

    /** 统一从生成页/终态回到 Form：复位返回标记并允许重新保存后续编辑的草稿。 */
    fun returnToForm(clearResult: Boolean = true, clearError: Boolean = false) {
        if (clearResult) run = null
        if (clearError) error = null
        enteredGeneratingFromForm = false
        draftSuspended = false
        viewMode = FormView.Form
    }

    fun loadPacks() {
        val serial = ++packCatalogSerial
        scope.launch {
            try {
                val catalog = api.promptPacks(template.name)
                if (serial != packCatalogSerial) return@launch
                packs = catalog.packs
                libraryThemes = catalog.themes
                if (selectedChoice.startsWith("pack:") && catalog.packs.none { "pack:${it.id}" == selectedChoice }) {
                    selectedChoice = ""
                }
                if (selectedChoice.startsWith("theme:") && catalog.themes.none { "theme:${it.label}" == selectedChoice }) {
                    selectedChoice = ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 保留已有缓存；本地列表为空时抽卡会显示读取失败提示，不误报“没有主题”。
            }
        }
    }

    LaunchedEffect(template.id, template.name) { loadPacks() }

    /** 抽卡：反向随机抽一条反向；正向从选中的词库主题/搭配主题（默认随机）里每类抽一条。 */
    fun drawRandomPrompt(spec: ParamSpec, negative: Boolean, choiceOverride: String? = null) {
        if (drawingField != null) return
        drawingField = spec.key
        scope.launch {
            try {
                val current = values[spec.key]?.toString().orEmpty().trim()
                val last = lastDrawnPrompts[spec.key].orEmpty().trim()
                if (!negative) {
                    val chosenChoice = choiceOverride ?: selectedChoice
                    val catalogSerial = ++packCatalogSerial
                    val fetchedCatalog = try {
                        api.promptPacks(template.name)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (packs.isEmpty() && libraryThemes.isEmpty()) {
                            Toast.makeText(
                                context,
                                "读取抽卡主题失败：${e.message ?: "网络错误"}",
                                Toast.LENGTH_SHORT,
                            ).show()
                            return@launch
                        }
                        null
                    }
                    if (fetchedCatalog != null && catalogSerial == packCatalogSerial) {
                        packs = fetchedCatalog.packs
                        libraryThemes = fetchedCatalog.themes
                        if (selectedChoice.startsWith("pack:") && fetchedCatalog.packs.none { "pack:${it.id}" == selectedChoice }) {
                            selectedChoice = ""
                        }
                        if (selectedChoice.startsWith("theme:") && fetchedCatalog.themes.none { "theme:${it.label}" == selectedChoice }) {
                            selectedChoice = ""
                        }
                    }
                    val availablePacks = fetchedCatalog?.packs ?: packs
                    val availableThemes = fetchedCatalog?.themes ?: libraryThemes
                    if (availablePacks.isEmpty() && availableThemes.isEmpty()) {
                        noPacksSpec = spec
                        return@launch
                    }
                    val requestedPackId = chosenChoice.removePrefix("pack:").takeIf {
                        chosenChoice.startsWith("pack:") && availablePacks.any { "pack:${it.id}" == chosenChoice }
                    }
                    val requestedTheme = chosenChoice.removePrefix("theme:").takeIf {
                        chosenChoice.startsWith("theme:") && availableThemes.any { "theme:${it.label}" == chosenChoice }
                    }
                    val exclude = lastDrawnPartTexts[spec.key].orEmpty()
                    val result = try {
                        api.drawPromptPack(
                            templateName = template.name,
                            packId = requestedPackId,
                            theme = requestedTheme,
                            exclude = exclude,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        if (e.code == 404 && (requestedPackId != null || requestedTheme != null)) {
                            // 选中的搭配包/主题已失效：清掉选择并退回随机主题重试一次。
                            selectedChoice = ""
                            try {
                                api.drawPromptPack(
                                    templateName = template.name,
                                    packId = null,
                                    theme = null,
                                    exclude = exclude,
                                )
                            } catch (retryError: ApiException) {
                                if (retryError.errorCode == "no_prompt_packs" || retryError.errorCode == "theme_empty") {
                                    noPacksSpec = spec
                                    return@launch
                                }
                                throw retryError
                            }
                        } else if (e.errorCode == "no_prompt_packs") {
                            noPacksSpec = spec
                            return@launch
                        } else if (e.errorCode == "theme_empty") {
                            Toast.makeText(context, "这个主题还没有可用的正向提示词", Toast.LENGTH_SHORT).show()
                            return@launch
                        } else {
                            throw e
                        }
                    }
                    values[spec.key] = result.positive
                    lastDrawnPrompts[spec.key] = result.positive
                    lastDrawnPartTexts[spec.key] = result.items.map { it.text }
                    return@launch
                }

                // 反向提示词：保持单条随机，不参与主题搭配。
                val ticket = WorkbenchStore.beginLoad("form", "prompts")
                val fetched = try {
                    api.prompts()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (fetched != null && WorkbenchStore.acceptLoad(ticket)) {
                    WorkbenchStore.savePrompts(fetched)
                }
                val library = fetched ?: WorkbenchStore.prompts.orEmpty()
                val candidates = library.filter {
                    it.isNegative && !it.disabled && it.text.isNotBlank()
                }
                if (candidates.isEmpty()) {
                    Toast.makeText(context, "反向提示词库还是空的", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val pool = candidates.filter {
                    val text = it.text.trim()
                    text.isNotEmpty() && text != current && text != last
                }.ifEmpty {
                    candidates.filter { it.text.trim() != current }
                }.ifEmpty { candidates }
                val picked = pool.random()
                values[spec.key] = picked.text
                lastDrawnPrompts[spec.key] = picked.text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "抽卡失败：${e.message ?: "网络错误"}", Toast.LENGTH_SHORT).show()
            } finally {
                drawingField = null
            }
        }
    }

    fun savePromptPack(name: String, description: String, templateText: String, shared: Boolean) {
        val spec = savePackSpec ?: return
        val body = values[spec.key]?.toString().orEmpty().trim()
        if (body.isBlank() || packSaving) return
        packSaving = true
        packSaveError = null
        scope.launch {
            try {
                val created = api.createPromptPack(
                    name = name,
                    positiveText = body,
                    description = description,
                    template = templateText.trim().ifBlank { null },
                    shared = if (isAdmin) shared else null,
                )
                val refreshedCatalog = try {
                    api.promptPacks(template.name)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val refreshedPacks = refreshedCatalog?.packs ?: (packs + created)
                packs = refreshedPacks
                libraryThemes = refreshedCatalog?.themes ?: libraryThemes
                selectedChoice = if (refreshedPacks.any { it.id == created.id }) "pack:${created.id}" else ""
                savePackSpec = null
                Toast.makeText(context, "已存为搭配主题「${created.name}」", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                packSaveError = e.message ?: "保存搭配失败，请检查网络"
            } finally {
                packSaving = false
            }
        }
    }

    fun timeoutRun(id: String, started: Long) {
        error = "生成超时（已超过 30 分钟），请到「任务」查看结果"
        WorkbenchStore.clearActiveRun(template.id)
        Notifications.notifyRunFinished(
            context = context,
            templateName = template.name,
            runId = id,
            status = "error",
            imageCount = 0,
            elapsedMs = System.currentTimeMillis() - started,
            error = "轮询超时（30 分钟）",
        )
        returnToForm(clearResult = true)
    }

    fun finishTerminalRun(id: String, started: Long, info: RunInfo) {
        run = info
        // 不再用服务端参数回填表单：用户生成中手动清空提示词时，完成后不应又冒出来。
        WorkbenchStore.clearActiveRun(template.id)
        // 若用户已经返回 Form（取消/后台完成等），允许继续编辑并重新保存草稿。
        if (viewMode == FormView.Form) draftSuspended = false
        if (info.status == "done" || info.status == "partial" || info.status == "error") {
            Notifications.notifyRunFinished(
                context = context,
                templateName = template.name,
                runId = id,
                status = info.status,
                imageCount = info.items.flatMap { it.images }.distinctBy { favKey(it) }.size,
                elapsedMs = System.currentTimeMillis() - started,
                error = info.items.firstOrNull { !it.error.isNullOrBlank() }?.error,
            )
        }
    }

    val pollRun: suspend (String, Long) -> Unit = poll@{ id, started ->
        val deadline = started + MAX_POLL_MS
        // 共享快照里还没有这条新任务时，先让它拉一次；之后状态/进度都读 RunMonitor。
        if (RunMonitor.state.value?.runs?.none { it.id == id } == true) {
            runCatching { RunMonitor.refreshNow() }
        }
        // RunMonitor 刚确认任务活跃后，才允许启动灵动岛前台服务。
        if (RunMonitor.state.value?.runs?.any { it.id == id && it.isActive } == true) {
            GenerationIslandService.ensureStarted(context)
        }
        var fallbackFailures = 0
        while (true) {
            if (System.currentTimeMillis() >= deadline) {
                timeoutRun(id, started)
                return@poll
            }
            val queued = RunMonitor.state.value?.runs?.firstOrNull { it.id == id }
            if (queued == null) {
                // 共享快照里暂时找不到（例如任务被后续 100 条挤出或共享轮询暂时失败）：低频兜底单查。
                val probe = try {
                    api.run(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val code = (e as? ApiException)?.code
                    if (code == 404 || code == 403) {
                        WorkbenchStore.clearActiveRun(template.id)
                        returnToForm(clearResult = true)
                        error = if (code == 404) "任务不存在或已结束" else "没有访问该任务的权限"
                        return@poll
                    }
                    fallbackFailures += 1
                    if (fallbackFailures >= 3) {
                        error = "连续 3 次获取生成进度失败：${e.message ?: "网络错误"}"
                        WorkbenchStore.clearActiveRun(template.id)
                        Notifications.notifyRunFinished(
                            context = context,
                            templateName = template.name,
                            runId = id,
                            status = "error",
                            imageCount = 0,
                            elapsedMs = System.currentTimeMillis() - started,
                            error = e.message ?: "网络错误",
                        )
                        return@poll
                    }
                    delay(1500L * fallbackFailures)
                    continue
                }
                fallbackFailures = 0
                if (probe.status == "queued" || probe.status == "running") {
                    run = probe
                    delay(1500L)
                    continue
                }
                finishTerminalRun(id, started, probe)
                return@poll
            }
            fallbackFailures = 0
            if (queued.isActive) {
                val snapshotFresh = RunMonitor.state.value?.let { snapshot ->
                    snapshot.lastSuccessAt > 0 &&
                        System.currentTimeMillis() - snapshot.lastSuccessAt < 5000L
                } == true
                if (!snapshotFresh) {
                    // 共享轮询停更（后台/网络中断）时不能一直等旧快照，直接单查后端
                    val probe = try {
                        api.run(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val code = (e as? ApiException)?.code
                        if (code == 404 || code == 403) {
                            WorkbenchStore.clearActiveRun(template.id)
                            returnToForm(clearResult = true)
                            error = if (code == 404) "任务不存在或已结束" else "没有访问该任务的权限"
                            return@poll
                        }
                        null
                    }
                    if (probe != null) {
                        if (probe.status == "queued" || probe.status == "running") {
                            run = probe
                            delay(1000L)
                        } else {
                            finishTerminalRun(id, started, probe)
                            return@poll
                        }
                        continue
                    }
                }
                delay(500L)
                continue
            }
            // RunMonitor 已确认终态：只拉一次完整详情（结果图、错误文案、参数）。
            var info: RunInfo? = null
            var detailFailures = 0
            while (info == null) {
                if (System.currentTimeMillis() >= deadline) {
                    timeoutRun(id, started)
                    return@poll
                }
                try {
                    info = api.run(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val code = (e as? ApiException)?.code
                    if (code == 404 || code == 403) {
                        WorkbenchStore.clearActiveRun(template.id)
                        returnToForm(clearResult = true)
                        error = if (code == 404) "任务不存在或已结束" else "没有访问该任务的权限"
                        return@poll
                    }
                    detailFailures += 1
                    if (detailFailures >= 3) {
                        error = "连续 3 次获取生成进度失败：${e.message ?: "网络错误"}"
                        WorkbenchStore.clearActiveRun(template.id)
                        Notifications.notifyRunFinished(
                            context = context,
                            templateName = template.name,
                            runId = id,
                            status = "error",
                            imageCount = 0,
                            elapsedMs = System.currentTimeMillis() - started,
                            error = e.message ?: "网络错误",
                        )
                        return@poll
                    }
                    delay(1000L * detailFailures)
                }
            }
            finishTerminalRun(id, started, info)
            return@poll
        }
    }

    val paramShape = remember(template.params) {
        template.params.joinToString("|") { spec ->
            "${spec.key}:${spec.type}:${spec.default}:${spec.options.joinToString(",")}:${spec.random}:${spec.integer}"
        }
    }
    // 服务端模板更新（自动同步/重新发布）带来新参数时补默认值，不覆盖用户已编辑的值
    LaunchedEffect(template.id, paramShape) {
        val allowed = template.params.map { it.key }.toSet()
        values.keys.filter { it !in allowed }.forEach { key ->
            values.remove(key)
            randomSeeds.remove(key)
            lastDrawnPrompts.remove(key)
        }
        template.params.forEach { spec ->
            if (spec.random && !randomSeeds.containsKey(spec.key)) randomSeeds[spec.key] = true
            if (!values.containsKey(spec.key)) {
                values[spec.key] = when (spec.type) {
                    "number" -> spec.default ?: 0
                    "bool" -> spec.default ?: false
                    "select" -> (spec.default as? String)?.takeIf { it.isNotBlank() }
                        ?: spec.options.firstOrNull().orEmpty()
                    "image" -> ""
                    else -> spec.default ?: ""
                }
            }
        }
    }
    LaunchedEffect(template.id) {
        // 先铺模板默认值，再用上次草稿覆盖（进程被系统回收 / App 被杀后回来输入不丢）
        template.params.forEach { spec ->
            if (spec.random) randomSeeds[spec.key] = true
            values[spec.key] = when (spec.type) {
                "number" -> spec.default ?: 0
                "bool" -> spec.default ?: false
                "select" -> (spec.default as? String)?.takeIf { it.isNotBlank() }
                    ?: spec.options.firstOrNull().orEmpty()
                "image" -> ""
                else -> spec.default ?: ""
            }
        }
        val draft = WorkbenchStore.draft(template.id) ?: return@LaunchedEffect
        val savedValues = draft.optJSONObject("values")
        if (savedValues != null) {
            template.params.forEach { spec ->
                if (!savedValues.has(spec.key) || savedValues.isNull(spec.key)) return@forEach
                val restoredValue = when (spec.type) {
                    "number" -> savedValues.optDouble(spec.key, Double.NaN)
                        .takeIf { it.isFinite() }
                        ?.let { if (spec.integer) it.toLong() else it }
                        ?: return@forEach
                    "bool" -> savedValues.optBoolean(spec.key, spec.default as? Boolean ?: false)
                    else -> savedValues.optString(spec.key)
                }
                values[spec.key] = restoredValue
            }
        }
        val savedSeeds = draft.optJSONObject("random_seeds")
        if (savedSeeds != null) {
            template.params.forEach { spec ->
                if (spec.random && savedSeeds.has(spec.key)) {
                    randomSeeds[spec.key] = savedSeeds.optBoolean(spec.key, true)
                }
            }
        }
        draft.optInt("batch", 0).takeIf { it in listOf(1, 2, 4, 8) }?.let { batch = it }
        if (draft.optBoolean("pro", false)) pro = true
    }

    // 表单变化自动存草稿：稍作防抖，避免输入每个字符都写盘。
    // 仅在用户编辑表单且没有提交生成时保存；离开页面时由 AppRoot 清除草稿。
    LaunchedEffect(template.id) {
        snapshotFlow {
            Triple(values.toMap(), randomSeeds.toMap(), batch to pro)
        }.collectLatest { (valueMap, seedMap, batchPro) ->
            delay(350)
            if (!draftSuspended && !busy && !checking && viewMode == FormView.Form) {
                WorkbenchStore.saveDraft(template.id, valueMap, seedMap, batchPro.first, batchPro.second)
            }
        }
    }

    LaunchedEffect(template.id) {
        if (restored == null) {
            checking = false
            return@LaunchedEffect
        }
        val saved = restored
        val elapsed = System.currentTimeMillis() - saved.startedAt
        if (saved.startedAt <= 0 || elapsed > MAX_POLL_MS) {
            WorkbenchStore.clearActiveRun(template.id)
            checking = false
            busy = false
            returnToForm(clearResult = true)
            error = "上次的生成任务已超过 30 分钟，已停止跟踪（可到「任务」查看结果）"
            return@LaunchedEffect
        }
        checking = true
        var failures = 0
        var first: RunInfo? = null
        while (first == null) {
            try {
                first = api.run(saved.runId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = (e as? ApiException)?.code
                if (code == 404 || code == 403) {
                    // 上次的任务已经结束/不存在（或不可见）：清掉残留记录，正常打开工作流表单
                    WorkbenchStore.clearActiveRun(template.id)
                    checking = false
                    busy = false
                    currentRunId = null
                    returnToForm(clearResult = true)
                    return@LaunchedEffect
                }
                failures += 1
                if (failures >= 2) {
                    checking = false
                    returnToForm(clearResult = true)
                    error = "获取上次生成状态失败：${e.message ?: "网络错误"}"
                    return@LaunchedEffect
                }
                delay(1000L * failures)
            }
        }
        val info = first ?: return@LaunchedEffect
        checking = false
        val active = info.status == "queued" || info.status == "running"
        if (!active) {
            // 已经完成/取消/失败：只清掉 activeRun 留在表单页，不再进入生成页；也不要回填旧提示词
            WorkbenchStore.clearActiveRun(template.id)
            busy = false
            currentRunId = null
            returnToForm(clearResult = true)
            return@LaunchedEffect
        }
        // 确认任务仍在进行：恢复生成页并继续轮询（只有进行中任务才把参数回填给后续调整/重试）
        hydratePromptValues(info.params)
        draftSuspended = true
        run = info
        busy = true
        currentRunId = saved.runId
        startedAt = saved.startedAt
        enteredGeneratingFromForm = true
        if (GenerationIsland.requiresPromotionSettings(context)) showPromotionPrompt = true
        viewMode = FormView.Generating
        try {
            pollRun(saved.runId, saved.startedAt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "恢复生成进度失败：${e.message ?: "未知错误"}"
            returnToForm(clearResult = true)
        } finally {
            busy = false
            if (run == null) returnToForm(clearResult = true)
        }
    }

    LaunchedEffect(busy) {
        if (!busy) {
            nowMs = System.currentTimeMillis()
            return@LaunchedEffect
        }
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(500)
        }
    }

    fun startGenerate() {
        if (busy || checking) return
        busy = true
        error = null
        run = null
        currentRunId = null
        startedAt = System.currentTimeMillis()
        nowMs = startedAt
        if (GenerationIsland.requiresPromotionSettings(context)) showPromotionPrompt = true
        showGeneratingFromForm()
        scope.launch {
            val start = startedAt
            try {
                val id = api.generate(
                    template.id,
                    submitValues(template, values, randomSeeds),
                    batch,
                    randomSeeds = randomSeedKeysForSubmit(template, randomSeeds),
                )
                // 已提交：清掉未提交草稿并暂停保存，完成/取消后重新进入表单恢复默认值。
                WorkbenchStore.clearDraft(template.id)
                draftSuspended = true
                currentRunId = id
                WorkbenchStore.saveActiveRun(id, template.id, start, promptTextNow())
                GenerationIslandService.startForRun(context, id, template.name, start, batch)
                pollRun(id, start)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "提交失败：${e.message ?: "未知错误"}"
                Notifications.notifyRunFinished(
                    context, template.name, "", "error", 0,
                    System.currentTimeMillis() - start, e.message ?: "提交失败",
                )
            } finally {
                busy = false
                if (run == null) returnToForm(clearResult = true)
            }
        }
    }

    fun cancelCurrent() {
        val id = currentRunId ?: return
        scope.launch {
            try {
                val cancelled = api.cancel(id)
                runCatching { RunMonitor.refreshNow() }
                if (cancelled) {
                    Toast.makeText(context, "已取消生成", Toast.LENGTH_SHORT).show()
                } else {
                    // 服务端说任务已经结束：同步一次结果并清掉 activeRun，别再对已完成任务反复取消
                    val info = runCatching { api.run(id) }.getOrNull()
                    WorkbenchStore.clearActiveRun(template.id)
                    if (info != null) {
                        run = info
                        if (info.status != "queued" && info.status != "running") busy = false
                    } else {
                        busy = false
                        currentRunId = null
                        returnToForm(clearResult = true)
                    }
                    Toast.makeText(context, "任务已经结束", Toast.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.code == 404) {
                    // 残留的旧任务：清掉并回到表单页，而不是一直停在「生成任务」页报任务不存在
                    WorkbenchStore.clearActiveRun(template.id)
                    currentRunId = null
                    busy = false
                    returnToForm(clearResult = true, clearError = true)
                    Toast.makeText(context, "任务不存在或已结束", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "取消失败：${e.message ?: "网络错误"}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(context, "取消失败：${e.message ?: "网络错误"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val handleGeneratingBack: () -> Unit = {
        if (enteredGeneratingFromForm) {
            returnToForm(clearResult = run != null && !busy)
        } else {
            // 从任务页直接查看进度进入的：返回上一页（任务页），不要落到工作流表单
            onBack()
        }
    }
    BackHandler(enabled = viewMode == FormView.Generating) { handleGeneratingBack() }

    val imeInsets = WindowInsets.ime
    when (viewMode) {
        FormView.Form -> {
            Column(Modifier.fillMaxSize()) {
                FormTopBar(template.name, onBack)
                Box(Modifier.weight(1f).fadeIntoPageBottom(30.dp).imePadding()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        item(key = "form-summary") {
                            GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(54.dp)
                                            .clip(RoundedCornerShape(17.dp))
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(Color(0xFF77C6FF), GlassColors.Blue, Color(0xFF5059EA))
                                                )
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            template.name.trim().take(1).ifBlank { "?" },
                                            color = Color.White,
                                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            template.name,
                                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = GlassColors.Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            buildString {
                                                append("${template.params.size} 个参数")
                                                WorkbenchStore.me?.remaining?.let { append(" · 剩 $it 张") }
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = if ((WorkbenchStore.me?.remaining ?: 1) <= 0) GlassColors.Danger else GlassColors.InkSoft,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    GlassSegmented(
                                        options = listOf("普通", "专业"),
                                        selectedIndex = if (pro) 1 else 0,
                                        onSelect = { pro = it == 1 },
                                        modifier = Modifier.width(118.dp),
                                    )
                                }
                            }
                        }
                        if (!isAdmin) {
                            item(key = "role-lock") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(GlassColors.OrangeSoft, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    GlassIconView(GlassIcon.Lock, Modifier.size(15.dp), tint = GlassColors.WarnInk)
                                    Text(
                                        "普通账号：仅可修改提示词、参考图和随机种子",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                                        color = GlassColors.WarnInk,
                                    )
                                }
                            }
                        }
                        if (prompts.isNotEmpty() || negatives.isNotEmpty()) {
                            item(key = "prompts-card") {
                                GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                    prompts.forEachIndexed { index, spec ->
                                        if (index > 0) Spacer(Modifier.height(12.dp))
                                        key(spec.key) {
                                            PromptInputRow(
                                                value = values[spec.key]?.toString().orEmpty(),
                                                onValueChange = { values[spec.key] = it },
                                                label = spec.label,
                                                placeholder = "描述你想要的画面…",
                                                minLines = if (spec.multiline) 4 else 2,
                                                maxLines = 8,
                                                onOpenPicker = { picker = spec },
                                                onDraw = { drawRandomPrompt(spec, negative = false) },
                                                drawing = drawingField == spec.key,
                                                themeLabel = when {
                                                    selectedChoice.startsWith("pack:") ->
                                                        packs.firstOrNull { "pack:${it.id}" == selectedChoice }?.name ?: "随机主题"
                                                    selectedChoice.startsWith("theme:") ->
                                                        selectedChoice.removePrefix("theme:")
                                                    else -> "随机主题"
                                                },
                                                onThemeClick = {
                                                    loadPacks()
                                                    themeSheetSpec = spec
                                                },
                                                onSavePack = {
                                                    packSaveError = null
                                                    savePackSpec = spec
                                                },
                                            )
                                        }
                                    }
                                    negatives.forEachIndexed { index, spec ->
                                        if (prompts.isNotEmpty() || index > 0) Spacer(Modifier.height(12.dp))
                                        key(spec.key) {
                                            PromptInputRow(
                                                value = values[spec.key]?.toString().orEmpty(),
                                                onValueChange = { values[spec.key] = it },
                                                label = spec.label.ifBlank { "反向提示词" },
                                                placeholder = "不想出现的画面…",
                                                minLines = 2,
                                                maxLines = 6,
                                                onOpenPicker = { picker = spec },
                                                onDraw = { drawRandomPrompt(spec, negative = true) },
                                                drawing = drawingField == spec.key,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (images.isNotEmpty()) {
                            item(key = "reference-card") {
                                GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "参考图",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = GlassColors.TextStrong,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        IosPill("可选", GlassColors.BlueDeep, GlassColors.BlueSoft)
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            "长边 ≤ 1280",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = GlassColors.InkFaint,
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    images.forEachIndexed { index, spec ->
                                        if (index > 0) Spacer(Modifier.height(12.dp))
                                        key(spec.key) {
                                            ParamField(
                                                api = api,
                                                context = context,
                                                spec = spec,
                                                value = values[spec.key],
                                                isAdmin = isAdmin,
                                            ) { values[spec.key] = it }
                                        }
                                    }
                                }
                            }
                        } else {
                            item(key = "reference-unavailable") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(GlassColors.Surface2, RoundedCornerShape(16.dp))
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(38.dp)
                                            .background(GlassColors.Surface, RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        GlassIconView(GlassIcon.Image, Modifier.size(19.dp), tint = GlassColors.InkSoft)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "当前工作流不读取参考图",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                            fontWeight = FontWeight.SemiBold,
                                            color = GlassColors.TextStrong,
                                        )
                                    }
                                }
                            }
                        }
                        if (choices.isNotEmpty()) {
                            item(key = "choices-card") {
                                GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                    choices.forEachIndexed { index, spec ->
                                        if (index > 0) Spacer(Modifier.height(14.dp))
                                        ChoiceField(
                                            spec = spec,
                                            value = values[spec.key] as? String,
                                            enabled = isAdmin,
                                        ) { values[spec.key] = it }
                                    }
                                }
                            }
                        }
                        if (pro && extras.isNotEmpty()) {
                            item(key = "advanced-card") {
                                GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                    Text(
                                        "专业参数",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = GlassColors.TextStrong,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    extras.forEachIndexed { index, spec ->
                                        if (index > 0) {
                                            Spacer(Modifier.height(12.dp))
                                            Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
                                            Spacer(Modifier.height(12.dp))
                                        }
                                        ParamField(
                                            api = api,
                                            context = context,
                                            spec = spec,
                                            value = values[spec.key],
                                            isAdmin = isAdmin,
                                            seedRandom = if (spec.random) randomSeeds[spec.key] ?: true else null,
                                            onToggleSeedRandom = {
                                                randomSeeds[spec.key] = !(randomSeeds[spec.key] ?: true)
                                            },
                                        ) { values[spec.key] = it }
                                    }
                                }
                            }
                        } else if (extras.isNotEmpty()) {
                            item(key = "pro-collapsed") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .liquidGlass(RoundedCornerShape(17.dp), GlassTone.Frost, elevation = 3.dp)
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) { pro = true }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(36.dp)
                                            .background(GlassColors.Surface2, RoundedCornerShape(11.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        GlassIconView(GlassIcon.Gear, Modifier.size(18.dp), tint = GlassColors.InkSoft)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "还有 ${extras.size} 个专业参数",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = GlassColors.Ink,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            extras.take(3).joinToString("、") { it.label } + if (extras.size > 3) "…" else "",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = GlassColors.InkSoft,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    GlassChevron(Modifier.size(17.dp))
                                }
                            }
                        }
                        item(key = "batch-card") {
                            GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "一次生成几张",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = GlassColors.Ink,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        listOf(1, 2, 4, 8).forEach { option ->
                                            val selected = batch == option
                                            Box(
                                                Modifier
                                                    .size(44.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .then(
                                                        if (selected) Modifier.background(GlassColors.Blue)
                                                        else Modifier.background(GlassColors.Surface2).border(1.dp, GlassColors.Line, RoundedCornerShape(12.dp))
                                                    )
                                                    .clickable(interactionSource = null, indication = null, role = Role.RadioButton) {
                                                        batch = option
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    option.toString(),
                                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (selected) Color.White else GlassColors.InkSoft,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        error?.let { message ->
                            if (viewMode == FormView.Form) {
                                item(key = "form-error") {
                                    Text(
                                        message,
                                        color = GlassColors.Danger,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                }
                            }
                        }
                        if (busy) {
                            item(key = "form-live") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .liquidGlass(RoundedCornerShape(16.dp), GlassTone.Frost, elevation = 3.dp)
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                            showGeneratingFromForm()
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = GlassColors.Blue)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        "正在生成 ${template.name}… 点击查看进度",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = GlassColors.Ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    GlassChevron(Modifier.size(16.dp))
                                }
                            }
                        } else if (run != null) {
                            item(key = "form-result-banner") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .liquidGlass(RoundedCornerShape(16.dp), GlassTone.Frost, elevation = 3.dp)
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                            showGeneratingFromForm()
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    GlassIconView(GlassIcon.Sparkles, Modifier.size(18.dp), tint = GlassColors.Blue)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        if (run?.status == "done") "生成完成，点击查看结果" else "生成已结束，点击查看结果",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = GlassColors.Ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    GlassChevron(Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                Box(Modifier.hideWhenImeVisible(imeInsets)) {
                    FormBottomBar(
                        checking = checking,
                        busy = busy,
                        run = run,
                        currentRunId = currentRunId,
                        batch = batch,
                        onGenerate = { startGenerate() },
                        onViewProgress = { showGeneratingFromForm() },
                        onCancel = { showCancelConfirm = true },
                    )
                }
            }
        }
        FormView.Generating -> {
            GeneratingView(
                api = api,
                template = template,
                run = run,
                liveRun = liveRun,
                busy = busy,
                error = error,
                currentRunId = currentRunId,
                startedAt = startedAt,
                nowMs = nowMs,
                promptText = promptTextNow(),
                onBack = handleGeneratingBack,
                onOpenTasks = onOpenTasks,
                onOpenGallery = onOpenGallery,
                onCancel = { showCancelConfirm = true },
                onRetry = { startGenerate() },
                onAdjust = {
                    returnToForm(clearResult = true, clearError = true)
                },
                onGoCreate = onOpenCreate,
            )
        }
    }

    picker?.let { spec ->
        val negative = isNegative(spec)
        PromptPickerSheet(
            api = api,
            kind = if (negative) "negative" else "positive",
            fieldLabel = spec.label.ifBlank { if (negative) "反向提示词" else "正向提示词" },
            currentText = values[spec.key]?.toString().orEmpty(),
            templateName = template.name,
            onPick = { text ->
                values[spec.key] = text
                picker = null
            },
            onDismiss = { picker = null },
        )
    }

    themeSheetSpec?.let { spec ->
        PromptThemePackSheet(
            packs = packs,
            themes = libraryThemes,
            selectedChoice = selectedChoice,
            onSelect = { choice ->
                themeSheetSpec = null
                selectedChoice = choice
                drawRandomPrompt(spec, negative = false, choiceOverride = choice)
            },
            onManage = {
                themeSheetSpec = null
                showPackManager = true
            },
            onDismiss = { themeSheetSpec = null },
        )
    }

    savePackSpec?.let { spec ->
        SavePromptPackDialog(
            text = values[spec.key]?.toString().orEmpty(),
            templateName = template.name,
            isAdmin = isAdmin,
            saving = packSaving,
            error = packSaveError,
            onSave = { name, description, templateText, shared ->
                savePromptPack(name, description, templateText, shared)
            },
            onDismiss = {
                if (!packSaving) {
                    savePackSpec = null
                    packSaveError = null
                }
            },
        )
    }

    noPacksSpec?.let { spec ->
        GlassDialog(
            title = "还没有可用的抽卡主题",
            message = "词库还没有可抽的正向提示词；可以先往词库存入提示词，或把当前内容存为搭配主题。",
            confirmLabel = "存为搭配",
            dismissLabel = "稍后",
            onConfirm = {
                noPacksSpec = null
                packSaveError = null
                savePackSpec = spec
            },
            onDismiss = { noPacksSpec = null },
        )
    }

    if (showPackManager) {
        PromptPackManagerOverlay(
            api = api,
            isAdmin = isAdmin,
            packs = packs,
            themes = libraryThemes,
            currentTemplate = template.name,
            onChanged = { loadPacks() },
            onBack = {
                showPackManager = false
                loadPacks()
            },
        )
    }

    if (showPromotionPrompt) {
        GlassDialog(
            title = "开启灵动胶囊",
            message = "系统需要为「像素光束」单独开启「实时通知 / 灵动胶囊」开关，生成进度才会显示在顶部灵动岛。请在系统设置里找到本应用并打开该开关，再返回 App。",
            confirmLabel = "去开启",
            dismissLabel = "暂不",
            onConfirm = {
                showPromotionPrompt = false
                runCatching { GenerationIsland.openPromotionSettings(context) }
            },
            onDismiss = { showPromotionPrompt = false },
        )
    }

    if (showCancelConfirm) {
        GlassDialog(
            title = "取消生成？",
            message = "「${template.name}」正在生成，取消后本次进度将丢失，需要重新提交。",
            confirmLabel = "取消生成",
            danger = true,
            onConfirm = {
                showCancelConfirm = false
                cancelCurrent()
            },
            onDismiss = { showCancelConfirm = false },
        )
    }
}

/* ───────────────────────── 顶栏 / 底部操作条 ───────────────────────── */

@Composable
private fun FormTopBar(name: String, onBack: () -> Unit) {
    Column(
        Modifier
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
                    "返回",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = GlassColors.Blue,
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = 88.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    Modifier
                        .size(27.dp)
                        .background(GlassColors.Blue, RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name.trim().take(1).ifBlank { "?" },
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = GlassColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
    }
}

@Composable
private fun FormBottomBar(
    checking: Boolean,
    busy: Boolean,
    run: RunInfo?,
    currentRunId: String?,
    batch: Int,
    onGenerate: () -> Unit,
    onViewProgress: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(GlassColors.Surface2),
    ) {
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
        Column(Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp)) {
            when {
                checking -> {
                    GlassButton(
                        onClick = {},
                        enabled = false,
                        filled = true,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 15.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("正在确认生成状态…", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                busy -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (currentRunId != null) {
                            SoftActionButton(
                                text = "取消",
                                onClick = onCancel,
                                modifier = Modifier.width(96.dp),
                                color = GlassColors.Danger,
                                background = GlassColors.RedSoft,
                            )
                        }
                        GlassButton(
                            onClick = onViewProgress,
                            filled = true,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 15.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text("查看生成进度", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        }
                    }
                }
                run != null -> {
                    GlassButton(
                        onClick = onViewProgress,
                        filled = true,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 15.dp),
                    ) {
                        GlassIconView(GlassIcon.Sparkles, Modifier.size(17.dp), tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("查看生成结果", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                else -> {
                    GlassButton(
                        onClick = onGenerate,
                        filled = true,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 15.dp),
                    ) {
                        GlassIconView(GlassIcon.Sparkles, Modifier.size(17.dp), tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (batch > 1) "生成 $batch 张" else "生成 1 张",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SoftActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = GlassColors.Ink,
    background: Color = GlassColors.Surface3,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(background)
            .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
            fontWeight = FontWeight.SemiBold,
            color = color.copy(alpha = if (enabled) 1f else 0.45f),
            maxLines = 1,
        )
    }
}

/* ───────────────────────── 生成中 / 完成 / 取消 ───────────────────────── */

@Composable
private fun GeneratingView(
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
                    queued = status == "queued" || (run == null && liveRun == null && currentRunId == null),
                    progress = progress,
                    error = error,
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(GlassColors.Surface2)
                .navigationBarsPadding(),
        ) {
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    completed -> {
                        SoftActionButton("继续调整", onClick = onAdjust, modifier = Modifier.weight(0.72f))
                        GlassButton(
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
                        GlassButton(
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
                        GlassButton(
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
                            color = GlassColors.Danger,
                            background = GlassColors.RedSoft,
                            enabled = currentRunId != null && busy,
                        )
                        GlassButton(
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
                                progress in 0..100 -> "模型正在生成 · $progress%"
                                else -> "模型正在生成"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatElapsed(elapsedSec),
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
                        "${template.name} · ${if (queued) "等待中" else "正在作画"}",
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
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = Color.White.copy(alpha = 0.77f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) {
            GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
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
                        .background(GlassColors.Surface2, RoundedCornerShape(15.dp))
                        .padding(horizontal = 13.dp, vertical = 12.dp),
                ) {
                    Text(
                        "本次提示词",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.5.sp,
                            letterSpacing = 0.4.sp,
                        ),
                        fontWeight = FontWeight.Bold,
                        color = GlassColors.InkFaint,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        promptText.ifBlank { "（未填写提示词）" },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 18.sp),
                        color = GlassColors.TextStrong,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (error != null) {
            Text(
                error,
                color = GlassColors.Danger,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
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
                        done -> GlassColors.Green
                        now -> GlassColors.Blue
                        else -> GlassColors.Surface3
                    },
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                done -> GlassIconView(GlassIcon.Check, Modifier.size(13.dp), tint = Color.White)
                now && number != null -> Text(
                    number.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                number != null -> Text(
                    number.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.Bold,
                    color = GlassColors.InkSoft,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            fontWeight = if (now) FontWeight.Bold else FontWeight.Medium,
            color = if (now) GlassColors.BlueDeep else GlassColors.InkSoft,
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
            .background(if (active) GlassColors.Green else GlassColors.Surface3),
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
                color = GlassColors.Ink,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                "${template.name} · ${images.size} 张 · 用时 ${formatElapsed(elapsedSec)} · 已保存到图库",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = GlassColors.InkSoft,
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
                    .background(GlassColors.OrangeSoft, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                GlassIconView(GlassIcon.Info, Modifier.size(15.dp), tint = GlassColors.WarnInk)
                Text(
                    if (failedItems.isNotEmpty()) {
                        "本次有 ${failedItems.size} 张未生成" + (failReason.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "") +
                            "。已成功的图片保留在上方。"
                    } else {
                        "部分图片生成失败，已成功的图片保留在上方。"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                    color = GlassColors.WarnInk,
                )
            }
        }
        if (images.isEmpty()) {
            EmptyState(
                icon = GlassIcon.Image,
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
                                    .background(GlassColors.Surface3)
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
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = GlassColors.Ink,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(9.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(GlassColors.Surface.copy(alpha = 0.92f))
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
                    GlassButton(
                        onClick = { if (!savingAll) onRetry() },
                        filled = true,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 12.dp),
                    ) {
                        GlassIconView(GlassIcon.Sparkles, Modifier.size(15.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("再来一张", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }
        GlassCard(
            Modifier.padding(horizontal = 16.dp).padding(top = 11.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        ) {
            ResultInfoRow("工作流", template.name)
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
            ResultInfoRow("提示词", promptText.ifBlank { "—" })
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(GlassColors.Line))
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
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = GlassColors.InkSoft,
            modifier = Modifier.width(68.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = GlassColors.Ink,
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
        GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 26.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyOrb(GlassIcon.Close, tint = GlassColors.Danger, background = GlassColors.RedSoft)
                Spacer(Modifier.height(14.dp))
                Text(
                    "已取消生成",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    fontWeight = FontWeight.Bold,
                    color = GlassColors.Ink,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    "参数已保留，可调整后重试。",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 18.sp),
                    color = GlassColors.InkSoft,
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
        GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 26.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyOrb(GlassIcon.Info, tint = GlassColors.Danger, background = GlassColors.RedSoft)
                Spacer(Modifier.height(14.dp))
                Text(
                    "生成失败",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    fontWeight = FontWeight.Bold,
                    color = GlassColors.Ink,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 18.sp),
                    color = GlassColors.InkSoft,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/* ───────────────────────── 参数控件 ───────────────────────── */

@Composable
private fun ChoiceField(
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
                    color = GlassColors.TextStrong,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!enabled) {
                    GlassIconView(GlassIcon.Lock, Modifier.size(12.dp), tint = GlassColors.InkFaint)
                }
            }
            Spacer(Modifier.height(8.dp))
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
            color = GlassColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            current,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
            color = GlassColors.InkSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 136.dp),
        )
        Spacer(Modifier.width(6.dp))
        if (!enabled) {
            Box(
                Modifier
                    .size(24.dp)
                    .background(GlassColors.Fill, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                GlassIconView(GlassIcon.Lock, Modifier.size(12.dp), tint = GlassColors.InkSoft)
            }
            Spacer(Modifier.width(5.dp))
        }
        GlassChevron(Modifier.size(16.dp))
    }
    if (sheet && enabled) {
        OptionSheet(
            title = spec.label,
            options = spec.options,
            selected = current,
            onSelect = onChange,
            onDismiss = { sheet = false },
        )
    }
}

@Composable
private fun ParamField(
    api: WorkbenchApi,
    context: android.content.Context,
    spec: ParamSpec,
    value: Any?,
    isAdmin: Boolean,
    seedRandom: Boolean? = null,
    onToggleSeedRandom: (() -> Unit)? = null,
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
                        color = GlassColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!isAdmin) {
                        Spacer(Modifier.width(6.dp))
                        GlassIconView(GlassIcon.Lock, Modifier.size(13.dp), tint = GlassColors.InkFaint)
                    }
                }
                Spacer(Modifier.width(10.dp))
                GlassSwitch(checked = value == true, onCheckedChange = { onChange(it) }, enabled = isAdmin)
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
                    color = GlassColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    (value as? String).orEmpty().ifBlank { "选择…" },
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                    color = GlassColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                Spacer(Modifier.width(6.dp))
                if (!isAdmin) {
                    Box(
                        Modifier.size(24.dp).background(GlassColors.Fill, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassIconView(GlassIcon.Lock, Modifier.size(12.dp), tint = GlassColors.InkSoft)
                    }
                    Spacer(Modifier.width(5.dp))
                }
                GlassChevron(Modifier.size(16.dp))
            }
            if (sheet && isAdmin) {
                OptionSheet(
                    title = spec.label,
                    options = spec.options,
                    selected = value as? String,
                    onSelect = { onChange(it) },
                    onDismiss = { sheet = false },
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
                            color = GlassColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        GlassSegmented(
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
                        GlassTextField(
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
                        color = GlassColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isAdmin) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier.size(24.dp).background(GlassColors.Fill, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            GlassIconView(GlassIcon.Lock, Modifier.size(12.dp), tint = GlassColors.InkSoft)
                        }
                        Spacer(Modifier.width(6.dp))
                    } else {
                        Spacer(Modifier.width(8.dp))
                    }
                    GlassTextField(
                        enabled = isAdmin,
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

        "image" -> ReferenceImageField(api, spec, value, onChange)

        else -> GlassTextField(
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

@Composable
private fun ReferenceImageField(
    api: WorkbenchApi,
    spec: ParamSpec,
    value: Any?,
    onChange: (Any?) -> Unit,
) {
    // 受控于表单值：草稿在首帧后才恢复、或切换模板时，参考图文件名都能同步显示。
    val name = (value as? String).orEmpty()
    var uploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var sourceSheet by remember { mutableStateOf(false) }
    var gallerySheet by remember { mutableStateOf(false) }
    var galleryBusyKey by remember { mutableStateOf<String?>(null) }
    var galleryError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        uploading = true
        uploadError = null
        galleryError = null
        scope.launch {
            try {
                val prepared = prepareImageForUpload(context, uri)
                val uploaded = api.uploadImage(
                    prepared.bytes,
                    "wb_${System.currentTimeMillis()}.${prepared.extension}",
                    prepared.mime,
                )
                onChange(uploaded)
            } catch (e: Exception) {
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
        scope.launch {
            try {
                val bytes = api.download(image)
                val prepared = prepareImageBytesForUpload(bytes, image.filename)
                val uploaded = api.uploadImage(
                    prepared.bytes,
                    "ref_${System.currentTimeMillis()}.${prepared.extension}",
                    prepared.mime,
                )
                onChange(uploaded)
                gallerySheet = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "处理选中的作品失败"
                galleryError = message
                uploadError = message
            } finally {
                uploading = false
                galleryBusyKey = null
            }
        }
    }

    val fieldLabel = spec.label.trim()
    Column(Modifier.fillMaxWidth()) {
        if (fieldLabel.isNotEmpty() && fieldLabel != "参考图" && fieldLabel != "图片") {
            Text(
                fieldLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                fontWeight = FontWeight.SemiBold,
                color = GlassColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(5.dp))
        }
        if (name.isBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(15.dp))
                    .background(GlassColors.BlueSoft)
                    .dashedBorder(GlassColors.Blue.copy(alpha = 0.38f), 1.dp, 15.dp)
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
                            Modifier.size(34.dp).background(GlassColors.BlueSoft, RoundedCornerShape(11.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (uploading && galleryBusyKey == null) {
                                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = GlassColors.Blue)
                            } else {
                                GlassIconView(GlassIcon.Upload, Modifier.size(18.dp), tint = GlassColors.Blue)
                            }
                        }
                        Text(
                            if (uploading && galleryBusyKey == null) "上传中…" else "相册上传",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = GlassColors.BlueInk,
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
                            Modifier.size(34.dp).background(GlassColors.BlueSoft, RoundedCornerShape(11.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            GlassIconView(GlassIcon.Image, Modifier.size(18.dp), tint = GlassColors.Blue)
                        }
                        Text(
                            "从作品选择",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = GlassColors.BlueInk,
                            maxLines = 1,
                        )
                    }
                }
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(GlassColors.Surface2, RoundedCornerShape(15.dp))
                    .clickable(enabled = !uploading, interactionSource = null, indication = null, role = Role.Button) {
                        sourceSheet = true
                    }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                        color = GlassColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (uploading) "上传中…" else "已上传 · 点击更换",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = GlassColors.InkSoft,
                    )
                }
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(GlassColors.Surface)
                        .clickable(role = Role.Button) {
                            uploadError = null
                            galleryError = null
                            onChange("")
                        }
                        .semantics { contentDescription = "移除参考图" },
                    contentAlignment = Alignment.Center,
                ) {
                    GlassIconView(GlassIcon.Close, Modifier.size(16.dp), tint = GlassColors.Danger)
                }
            }
        }
        uploadError?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = GlassColors.Danger, style = MaterialTheme.typography.labelSmall)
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
        containerColor = GlassColors.Sheet,
        scrimColor = GlassColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(GlassColors.Handle))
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
                    color = GlassColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                if (loading) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GlassColors.Blue)
                } else if (items.isNotEmpty()) {
                    Text("${items.size} 张", style = MaterialTheme.typography.labelSmall, color = GlassColors.InkFaint)
                }
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    color = GlassColors.Danger,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            when {
                loading && items.isEmpty() -> {
                    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = GlassColors.Blue, strokeWidth = 2.5.dp)
                    }
                }
                items.isEmpty() -> {
                    EmptyState(
                        icon = GlassIcon.Image,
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

private fun formatNumberValue(value: Any?, integer: Boolean): String = when (value) {
    null -> ""
    is String -> value
    is Number -> {
        val d = value.toDouble()
        when {
            !d.isFinite() -> value.toString()
            integer -> value.toLong().toString()
            else -> BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
        }
    }
    else -> value.toString()
}

private fun filterNumberInput(text: String, integer: Boolean): String {
    val negative = text.trimStart().startsWith("-")
    val body = text.replace("-", "")
    val digits = if (integer) {
        body.filter { it.isDigit() }
    } else {
        val firstDot = body.indexOf('.')
        if (firstDot < 0) {
            body.filter { it.isDigit() }
        } else {
            body.filterIndexed { index, c -> c.isDigit() || (c == '.' && index == firstDot) }
        }
    }
    return (if (negative) "-" else "") + digits
}

private fun stepDecimals(step: Double?): Int {
    if (step == null || !step.isFinite() || step <= 0.0) return 0
    return BigDecimal.valueOf(step).stripTrailingZeros().scale().coerceIn(0, 6)
}

internal fun coerceNumberForSubmit(spec: ParamSpec, raw: Any?): Any? {
    val text = (raw as? Number)?.toString() ?: raw?.toString().orEmpty()
    if (spec.integer) {
        var longValue = text.trim().toLongOrNull()
            ?: text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
            ?: return null
        spec.min?.let { if (longValue.toDouble() < it) longValue = it.toLong() }
        spec.max?.let { if (longValue.toDouble() > it) longValue = it.toLong() }
        return if (longValue in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
            longValue.toInt()
        } else {
            longValue
        }
    }
    var value = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    spec.min?.let { if (value < it) value = it }
    spec.max?.let { if (value > it) value = it }
    val decimals = stepDecimals(spec.step)
    if (decimals > 0) {
        value = BigDecimal.valueOf(value)
            .setScale(decimals, java.math.RoundingMode.HALF_UP)
            .toDouble()
    }
    return value
}

internal fun submitValues(
    template: TemplateDetail,
    values: Map<String, Any?>,
    randomSeeds: Map<String, Boolean>,
): Map<String, Any?> = buildMap {
    template.params.forEach { spec ->
        if (spec.random && (randomSeeds[spec.key] ?: true)) return@forEach
        val converted = when (spec.type) {
            "number" -> coerceNumberForSubmit(spec, values[spec.key])
            "bool" -> values[spec.key] as? Boolean ?: false
            "select" -> (values[spec.key] as? String)?.takeIf { it.isNotBlank() }
                ?: spec.options.firstOrNull().orEmpty()
            else -> values[spec.key]?.toString().orEmpty()
        }
        put(spec.key, converted)
    }
}

private fun formatElapsed(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

/** 键盘弹出时把底部生成条收起（高度置 0），让列表自己在键盘上方滚动，避免输入时整页被反复挤压晃动。 */
private fun Modifier.hideWhenImeVisible(insets: WindowInsets): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (insets.getBottom(this) > 0) {
        layout(placeable.width, 0) {}
    } else {
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}
