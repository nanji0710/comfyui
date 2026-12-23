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
                            WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(54.dp)
                                            .clip(RoundedCornerShape(17.dp))
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(Color(0xFF77C6FF), WbColors.Blue, Color(0xFF5059EA))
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
                                            color = WbColors.Ink,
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
                                            color = if ((WorkbenchStore.me?.remaining ?: 1) <= 0) WbColors.Danger else WbColors.InkSoft,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    WbSegmented(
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
                                        .background(WbColors.OrangeSoft, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    WbIconView(WbIcon.Lock, Modifier.size(15.dp), tint = WbColors.WarnInk)
                                    Text(
                                        "普通账号：仅可修改提示词、参考图和随机种子",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                                        color = WbColors.WarnInk,
                                    )
                                }
                            }
                        }
                        if (prompts.isNotEmpty() || negatives.isNotEmpty()) {
                            item(key = "prompts-card") {
                                WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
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
                                WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "参考图",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = WbColors.TextStrong,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        IosPill("可选", WbColors.BlueDeep, WbColors.BlueSoft)
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            "长边 ≤ 1280",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = WbColors.InkFaint,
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
                                        .background(WbColors.Surface2, RoundedCornerShape(16.dp))
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(38.dp)
                                            .background(WbColors.Surface, RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        WbIconView(WbIcon.Image, Modifier.size(19.dp), tint = WbColors.InkSoft)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "当前工作流不读取参考图",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                            fontWeight = FontWeight.SemiBold,
                                            color = WbColors.TextStrong,
                                        )
                                    }
                                }
                            }
                        }
                        if (choices.isNotEmpty()) {
                            item(key = "choices-card") {
                                WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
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
                                WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(15.dp)) {
                                    Text(
                                        "专业参数",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = WbColors.TextStrong,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    extras.forEachIndexed { index, spec ->
                                        if (index > 0) {
                                            Spacer(Modifier.height(12.dp))
                                            Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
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
                                        .liquidGlass(RoundedCornerShape(17.dp), WbTone.Surface, elevation = 3.dp)
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) { pro = true }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(36.dp)
                                            .background(WbColors.Surface2, RoundedCornerShape(11.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        WbIconView(WbIcon.Gear, Modifier.size(18.dp), tint = WbColors.InkSoft)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "还有 ${extras.size} 个专业参数",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = WbColors.Ink,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            extras.take(3).joinToString("、") { it.label } + if (extras.size > 3) "…" else "",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = WbColors.InkSoft,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    WbChevron(Modifier.size(17.dp))
                                }
                            }
                        }
                        item(key = "batch-card") {
                            WbCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "一次生成几张",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = WbColors.Ink,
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
                                                        if (selected) Modifier.background(WbColors.Blue)
                                                        else Modifier.background(WbColors.Surface2).border(1.dp, WbColors.Line, RoundedCornerShape(12.dp))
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
                                                    color = if (selected) Color.White else WbColors.InkSoft,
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
                                        color = WbColors.Danger,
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
                                        .liquidGlass(RoundedCornerShape(16.dp), WbTone.Surface, elevation = 3.dp)
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                            showGeneratingFromForm()
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        "正在生成 ${template.name}… 点击查看进度",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = WbColors.Ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WbChevron(Modifier.size(16.dp))
                                }
                            }
                        } else if (run != null) {
                            item(key = "form-result-banner") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .liquidGlass(RoundedCornerShape(16.dp), WbTone.Surface, elevation = 3.dp)
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                            showGeneratingFromForm()
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WbIconView(WbIcon.Sparkles, Modifier.size(18.dp), tint = WbColors.Blue)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        if (run?.status == "done") "生成完成，点击查看结果" else "生成已结束，点击查看结果",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = WbColors.Ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WbChevron(Modifier.size(16.dp))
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
        WbDialog(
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
        WbDialog(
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
        WbDialog(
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
            .background(WbColors.Surface2)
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
                WbIconView(WbIcon.ArrowLeft, Modifier.size(19.dp), tint = WbColors.Blue)
                Text(
                    "返回",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = WbColors.Blue,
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
                        .background(WbColors.Blue, RoundedCornerShape(9.dp)),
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
                    color = WbColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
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
            .background(WbColors.Surface2),
    ) {
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(WbColors.Line))
        Column(Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp)) {
            when {
                checking -> {
                    WbButton(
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
                                color = WbColors.Danger,
                                background = WbColors.RedSoft,
                            )
                        }
                        WbButton(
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
                    WbButton(
                        onClick = onViewProgress,
                        filled = true,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 15.dp),
                    ) {
                        WbIconView(WbIcon.Sparkles, Modifier.size(17.dp), tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("查看生成结果", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                else -> {
                    WbButton(
                        onClick = onGenerate,
                        filled = true,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 15.dp),
                    ) {
                        WbIconView(WbIcon.Sparkles, Modifier.size(17.dp), tint = Color.White)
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
internal fun SoftActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = WbColors.Ink,
    background: Color = WbColors.Surface3,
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


internal fun formatNumberValue(value: Any?, integer: Boolean): String = when (value) {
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

internal fun filterNumberInput(text: String, integer: Boolean): String {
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

internal fun stepDecimals(step: Double?): Int {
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

internal fun formatFormElapsed(seconds: Long): String {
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
