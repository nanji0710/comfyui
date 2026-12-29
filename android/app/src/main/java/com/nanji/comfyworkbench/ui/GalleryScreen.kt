package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.CompositionLocalProvider
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.imageLoader
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.nanji.comfyworkbench.data.GalleryRun
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.ImageRef
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.withoutSeeds
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class GalleryItem(val image: ImageRef, val run: GalleryRun)
private data class DayGroup(val day: String, val items: List<GalleryItem>)

private fun shortTemplateLabel(name: String): String = name.ifBlank { "未命名" }

@Composable
private fun GalleryFilterSegments(
    filters: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .height(44.dp)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        filters.forEach { (key, label) ->
            val selected = key == selectedKey
            val shape = RoundedCornerShape(50)
            Box(
                Modifier
                    .height(40.dp)
                    .clip(shape)
                    .background(if (selected) WbColors.BlueSoft else WbColors.Surface, shape)
                    .border(1.dp, if (selected) WbColors.Blue.copy(alpha = 0.36f) else WbColors.Line, shape)
                    .selectable(
                        selected = selected,
                        interactionSource = null,
                        indication = null,
                        role = Role.RadioButton,
                        onClick = { onSelect(key) },
                    )
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) WbColors.BlueDeep else WbColors.InkSoft,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun GalleryGlassCircle(
    icon: WbIcon,
    description: String,
    onClick: () -> Unit,
) {
    val highlight = rememberInteractiveHighlight(intensity = 0.7f)
    Box(
        Modifier
            .size(44.dp)
            .wbPressScale(highlight, grow = true, amount = 0.05f)
            .wbLiquidGlass(RoundedCornerShape(50), elevation = 8.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .then(highlight.modifier)
            .then(highlight.gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        WbIconView(icon, Modifier.size(22.dp), tint = WbColors.BlueDeep)
    }
}


@Composable
private fun GalleryBarDivider(onDark: Boolean = false) {
    Box(
        Modifier
            .width(1.dp)
            .height(22.dp)
            .background(if (onDark) Color.White.copy(alpha = 0.24f) else WbColors.Line),
    )
}

/** 方案 B 的作品页：筛选胶囊 + 3 列按日分组 + 多选底部操作栏 + 深色全屏看图器。 */
@Composable
internal fun GalleryScreen(
    api: WorkbenchApi,
    onGoCreate: () -> Unit = {},
    onSelectingChange: (Boolean) -> Unit = {},
    onOpenTemplate: (String, String) -> Unit = { _, _ -> },
) {
    var runs by remember { mutableStateOf(WorkbenchStore.gallery) }
    var favorites by remember { mutableStateOf(WorkbenchStore.favorites ?: emptySet()) }
    var viewer by remember { mutableStateOf<GalleryItem?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var visibleCount by remember { mutableStateOf(GALLERY_PAGE) }
    var filterKey by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var nextBefore by remember { mutableStateOf<Double?>(null) }
    var nextBeforeId by remember { mutableStateOf("") }
    var loadingMore by remember { mutableStateOf(false) }
    var loadGeneration by remember { mutableStateOf(0) }
    var selecting by remember { mutableStateOf(false) }
    val galleryBackdrop = rememberWbBackdrop()
    // 顶部三个玻璃圆钮的背景采样层（整页底色渐变）；按钮在列表捕获层内部，
    // 不能采样 galleryBackdrop（会自采样），用独立背景层获得真实液态玻璃材质。
    val actionsBackdrop = rememberLayerBackdrop { drawPageBackdrop() }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf<List<ImageRef>?>(null) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val gridState = WorkbenchStore.galleryScroll
    val cacheRevision by WorkbenchStore.cacheRevision.collectAsState()

    LaunchedEffect(cacheRevision) {
        if (runs == null || runs?.isEmpty() == true) {
            WorkbenchStore.gallery?.let { runs = it }
            WorkbenchStore.favorites?.let { favorites = it }
        }
    }

    LaunchedEffect(selecting) { onSelectingChange(selecting) }
    DisposableEffect(Unit) {
        onDispose { onSelectingChange(false) }
    }
    BackHandler(enabled = selecting) {
        selecting = false
        selected = emptySet()
    }
    LaunchedEffect(filterKey) {
        visibleCount = GALLERY_PAGE
        selected = emptySet()
    }

    var liveRefresh by remember { mutableStateOf(0) }
    // 进入作品页 / 点刷新 / 任务结束后都强制拉一次；先用内存里的旧列表占位，
    // 不再因为「缓存还没过期」而跳过刷新导致新图一直不出现。
    LaunchedEffect(reload, liveRefresh) {
        loading = true
        loadingMore = false
        val generation = loadGeneration + 1
        loadGeneration = generation
        val ticket = WorkbenchStore.beginLoad("gallery", "gallery")
        loadError = null
        try {
            coroutineScope {
                val galleryDeferred = async {
                    try {
                        Result.success(api.galleryPage(GALLERY_FETCH_LIMIT))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val favDeferred = async {
                    try {
                        Result.success(api.favorites())
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val gallery = galleryDeferred.await()
                val favs = favDeferred.await().getOrNull()
                if (generation == loadGeneration && WorkbenchStore.acceptLoad(ticket)) {
                    favs?.let { favorites = it }
                    gallery.onSuccess { page ->
                        WorkbenchStore.saveGallery(page.runs, favs)
                        runs = page.runs
                        nextBefore = page.nextBefore
                        nextBeforeId = page.nextBeforeId
                        loadError = null
                    }.onFailure {
                        loadError = it.message ?: "网络错误"
                        if (runs == null) runs = emptyList()
                    }
                }
            }
        } finally {
            if (generation == loadGeneration) loading = false
        }
    }

    // 所有页面共用 RunMonitor 的任务状态：停留在作品页时检测到有任务结束就立即刷新作品。
    val monitorState by RunMonitor.state.collectAsState()
    DisposableEffect(Unit) {
        RunMonitor.watch("gallery")
        onDispose { RunMonitor.unwatch("gallery") }
    }
    var lastActiveIds by remember {
        mutableStateOf(WorkbenchStore.queue.orEmpty().filter { it.isActive }.map { it.id }.toSet())
    }
    var islandStarted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // 进入作品页时若共享状态里没有活跃任务，轻量拉一次确认是否刚提交了新任务。
        if (monitorState?.runs?.any { it.isActive } != true) {
            RunMonitor.refreshNow(minIntervalMs = 600L)
        }
    }
    LaunchedEffect(monitorState?.runs) {
        val runsNow = monitorState?.runs ?: return@LaunchedEffect
        val activeNow = runsNow.filter { it.isActive }.map { it.id }.toSet()
        if (activeNow.isNotEmpty()) {
            if (!islandStarted) {
                islandStarted = true
                GenerationIslandService.ensureStarted(context)
                RunMonitor.ensurePolling()
            }
        } else {
            islandStarted = false
        }
        if (lastActiveIds.any { it !in activeNow }) liveRefresh += 1
        lastActiveIds = activeNow
    }

    val allItems = remember(runs) {
        val seen = HashSet<String>()
        runs.orEmpty().flatMap { run -> run.images.map { GalleryItem(it, run) } }
            .filter { seen.add(favKey(it.image)) }
    }
    val filters = remember(allItems) {
        buildList {
            add("all" to "全部")
            add("fav" to "收藏")
            allItems.map { shortTemplateLabel(it.run.templateName) }.distinct().forEach { label ->
                add("tpl:$label" to label)
            }
        }
    }
    val filteredItems = remember(allItems, filterKey, favorites, query) {
        val base = when {
            filterKey == "all" -> allItems
            filterKey == "fav" -> allItems.filter { favKey(it.image) in favorites }
            filterKey.startsWith("tpl:") -> {
                val label = filterKey.removePrefix("tpl:")
                allItems.filter { shortTemplateLabel(it.run.templateName) == label }
            }
            else -> allItems
        }
        val keyword = query.trim().lowercase()
        if (keyword.isEmpty()) base else base.filter { item ->
            item.run.prompt.lowercase().contains(keyword) ||
                item.run.negative.lowercase().contains(keyword) ||
                item.run.templateName.lowercase().contains(keyword) ||
                item.image.filename.lowercase().contains(keyword)
        }
    }
    val visibleItems = remember(filteredItems, visibleCount) { filteredItems.take(visibleCount) }
    val groups = remember(visibleItems) {
        visibleItems.groupBy { dayLabel(it.run.createdAt) }
            .map { (day, items) -> DayGroup(day, items) }
    }

    fun applyDelete(images: List<ImageRef>) {
        if (images.isEmpty() || batchBusy) return
        confirmDelete = null
        val keys = images.map { favKey(it) }.toSet()
        scope.launch {
            val epoch = WorkbenchStore.epoch
            try {
                val removed = api.deleteImages(images)
                if (epoch != WorkbenchStore.epoch) return@launch
                val allRemoved = removed >= images.size
                if (allRemoved) {
                    val next = runs.orEmpty()
                        .map { run -> run.copy(images = run.images.filter { favKey(it) !in keys }) }
                        .filter { it.images.isNotEmpty() }
                    runs = next
                    favorites = favorites - keys
                    WorkbenchStore.saveGallery(next, favorites)
                    viewer?.let { if (favKey(it.image) in keys) viewer = null }
                } else {
                    // 服务端可能跳过无法删除的文件：重新拉取权威作品与收藏，避免隐藏仍在的图
                    val freshRuns = runCatching { api.gallery(GALLERY_FETCH_LIMIT) }.getOrNull()
                    val freshFavs = runCatching { api.favorites() }.getOrNull()
                    if (epoch != WorkbenchStore.epoch) return@launch
                    if (freshRuns != null) {
                        runs = freshRuns
                        WorkbenchStore.saveGallery(freshRuns, freshFavs ?: favorites)
                    }
                    if (freshFavs != null) favorites = freshFavs
                }
                Toast.makeText(context, "已删除 $removed 张", Toast.LENGTH_SHORT).show()
                selected = emptySet()
                selecting = false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "删除失败：${e.message}", Toast.LENGTH_LONG).show()
                confirmDelete = null
            }
        }
    }

    fun batchFavorite() {
        val images = allItems.filter { favKey(it.image) in selected }.map { it.image }
        if (images.isEmpty() || batchBusy) return
        batchBusy = true
        scope.launch {
            val epoch = WorkbenchStore.epoch
            var ok = 0
            var lastError: String? = null
            val succeeded = mutableSetOf<String>()
            for (chunk in images.chunked(400)) {
                val result = runCatching { api.bulkFavorite(chunk, true) }
                val updated = result.getOrNull()
                if (updated != null && updated >= chunk.size) {
                    ok += chunk.size
                    succeeded.addAll(chunk.map { favKey(it) })
                } else {
                    lastError = result.exceptionOrNull()?.message ?: "服务端只更新了 ${updated ?: 0}/${chunk.size} 张"
                    break
                }
            }
            if (epoch == WorkbenchStore.epoch) {
                if (succeeded.isNotEmpty()) {
                    favorites = favorites + succeeded
                    WorkbenchStore.updateFavorites(favorites)
                }
                batchBusy = false
                selecting = false
                selected = emptySet()
                val msg = when {
                    ok == images.size -> "已收藏 $ok 张"
                    ok > 0 -> "已收藏 $ok 张，其余失败：" + (lastError ?: "请重试")
                    else -> "收藏失败：" + (lastError ?: "未知错误")
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            } else {
                batchBusy = false
            }
        }
    }

    fun loadMoreFromServer() {
        val before = nextBefore ?: return
        if (loadingMore || loading) return
        loadingMore = true
        val generation = loadGeneration
        val beforeId = nextBeforeId
        scope.launch {
            val epoch = WorkbenchStore.epoch
            val page = try {
                api.galleryPage(GALLERY_FETCH_LIMIT, before, beforeId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == loadGeneration && epoch == WorkbenchStore.epoch) {
                    loadingMore = false
                    Toast.makeText(context, "加载更多失败：" + (e.message ?: "网络错误"), Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            if (generation != loadGeneration || epoch != WorkbenchStore.epoch) return@launch
            val existingIds = runs.orEmpty().map { it.id }.toSet()
            val merged = runs.orEmpty() + page.runs.filter { it.id !in existingIds }
            runs = merged
            nextBefore = page.nextBefore
            nextBeforeId = page.nextBeforeId
            visibleCount += GALLERY_PAGE
            WorkbenchStore.saveGallery(merged, favorites)
            loadingMore = false
        }
    }

    fun batchDownload() {
        val images = allItems.filter { favKey(it.image) in selected }.map { it.image }
        if (images.isEmpty() || batchBusy) return
        batchBusy = true
        batchProgress = 0 to images.size
        scope.launch {
            var ok = 0
            var lastError: String? = null
            try {
                for ((index, image) in images.withIndex()) {
                    try {
                        val bytes = api.download(image)
                        saveImageToGallery(context, bytes, image.filename)
                        ok += 1
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e.message
                    }
                    batchProgress = (index + 1) to images.size
                }
            } finally {
                batchBusy = false
                batchProgress = null
            }
            // 批量保存结束后退出选择态（与批量收藏一致），避免底部操作栏一直占着
            if (ok > 0) {
                selected = emptySet()
                selecting = false
            }
            Toast.makeText(
                context,
                if (ok > 0) "已保存 $ok 张到相册" + (lastError?.let { "，${images.size - ok} 张失败" } ?: "")
                else "保存失败：${lastError ?: "未知错误"}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun batchShare() {
        val images = allItems.filter { favKey(it.image) in selected }.map { it.image }
        if (images.isEmpty() || batchBusy) return
        batchBusy = true
        batchProgress = 0 to images.size
        scope.launch {
            var lastError: String? = null
            try {
                val uris = ArrayList<android.net.Uri>()
                withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                    images.forEachIndexed { index, image ->
                        try {
                            val bytes = api.download(image)
                            val safeName = image.filename.replace(Regex("[\\/:*?\"<>|]"), "_").ifBlank { "workbench-$index.png" }
                            val target = File(dir, "$index-$safeName")
                            target.writeBytes(bytes)
                            uris.add(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target))
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            lastError = e.message
                        }
                        withContext(Dispatchers.Main) {
                            batchProgress = (index + 1) to images.size
                        }
                    }
                }
                if (uris.isNotEmpty()) {
                    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = "image/*"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "分享作品"))
                    selected = emptySet()
                    selecting = false
                }
                Toast.makeText(
                    context,
                    if (uris.isNotEmpty()) "已打开分享（${uris.size} 张）" else "分享失败：${lastError ?: "没有可分享的图片"}",
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "分享失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            } finally {
                batchBusy = false
                batchProgress = null
            }
        }
    }

    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Box(Modifier.fillMaxSize().layerBackdrop(actionsBackdrop))
        if (runs == null) {
            GallerySkeleton()
        } else {
            val favoriteCount = remember(allItems, favorites) {
                allItems.count { favKey(it.image) in favorites }
            }
            val subtitle = when {
                selecting -> "已选 ${selected.size} 张"
                loading -> "刷新中… · 共 ${filteredItems.size} 张"
                else -> buildString {
                    append("共 ${filteredItems.size} 张")
                    if (favoriteCount > 0) append(" · 收藏 $favoriteCount")
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 100.dp),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(galleryBackdrop),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = if (selecting) 104.dp else 136.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-head") {
                    LargeHead(
                        title = if (selecting) "已选 ${selected.size} 张" else "作品",
                        subtitle = if (selecting) "点按图片继续选择" else subtitle,
                        actions = {
                            CompositionLocalProvider(LocalWbBackdrop provides actionsBackdrop) {
                                if (selecting) {
                                    GalleryGlassCircle(
                                        icon = WbIcon.Close,
                                        description = "取消选择",
                                        onClick = {
                                            selecting = false
                                            selected = emptySet()
                                        },
                                    )
                                } else {
                                    CircleRefreshButton(
                                        loading = loading,
                                        onClick = { if (!loading) reload += 1 },
                                        contentDescription = "刷新作品",
                                    )
                                    GalleryGlassCircle(
                                        icon = if (searching) WbIcon.Close else WbIcon.Search,
                                        description = if (searching) "关闭搜索" else "搜索作品",
                                        onClick = {
                                            if (searching) {
                                                searching = false
                                                query = ""
                                            } else {
                                                searching = true
                                            }
                                        },
                                    )
                                    if (allItems.isNotEmpty()) {
                                        GalleryGlassCircle(
                                            icon = WbIcon.Check,
                                            description = "选择作品",
                                            onClick = {
                                                selecting = true
                                                selected = emptySet()
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-filters") {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        GalleryFilterSegments(
                            filters = filters,
                            selectedKey = filterKey,
                            onSelect = { key ->
                                filterKey = key
                                selected = emptySet()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (searching) {
                            Spacer(Modifier.height(8.dp))
                            WbTextField(
                                value = query,
                                onValueChange = { query = it },
                                label = "",
                                placeholder = "搜索提示词 / 模板 / 文件名",
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                loadError?.let { message ->
                    item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-error") {
                        WbCard(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            onClick = { reload += 1 },
                            contentPadding = PaddingValues(13.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WbIconView(WbIcon.Info, Modifier.size(16.dp), tint = WbColors.Danger)
                                Text(
                                    "刷新失败：$message",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = WbColors.Danger,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "重试",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = WbColors.Blue,
                                )
                            }
                        }
                    }
                }
                if (groups.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-empty") {
                        if (allItems.isEmpty()) {
                            EmptyState(
                                icon = WbIcon.Image,
                                title = if (loadError != null) "作品读取失败" else "还没有作品",
                                message = if (loadError != null) loadError.orEmpty() else "",
                                actionLabel = if (loadError != null) "重试" else "去创作",
                                onAction = if (loadError != null) ({ reload += 1 }) else onGoCreate,
                            )
                        } else {
                            EmptyState(
                                icon = WbIcon.Image,
                                title = "没有符合条件的作品",
                                actionLabel = "查看全部",
                                onAction = {
                                    filterKey = "all"
                                    query = ""
                                    searching = false
                                },
                            )
                        }
                    }
                }
                groups.forEach { group ->
                    item(span = { GridItemSpan(maxLineSpan) }, key = "day-${group.day}") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp, end = 2.dp, top = 9.dp, bottom = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                group.day,
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                fontWeight = FontWeight.Bold,
                                color = WbColors.Ink,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${group.items.size} 张",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                color = WbColors.InkFaint,
                            )
                        }
                    }
                    gridItemsIndexed(group.items) { _, item ->
                        val imageKey = favKey(item.image)
                        val checked = imageKey in selected
                        val isFav = imageKey in favorites
                        Box(
                            Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, WbColors.Line, RoundedCornerShape(14.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (selecting) {
                                            selected = if (checked) selected - imageKey else selected + imageKey
                                        } else {
                                            viewer = item
                                        }
                                    },
                                    onLongClick = {
                                        if (!selecting) {
                                            selecting = true
                                            selected = selected + imageKey
                                        }
                                    },
                                ),
                        ) {
                            AuthedImage(
                                api = api,
                                image = item.image,
                                width = 360,
                                contentDescription = item.run.templateName.ifBlank { item.image.filename },
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (selecting) {
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .background(
                                            if (checked) WbColors.Blue.copy(alpha = 0.24f)
                                            else Color.Black.copy(alpha = 0.08f)
                                        )
                                )
                                if (checked) {
                                    Box(
                                        Modifier
                                            .matchParentSize()
                                            .border(3.dp, WbColors.Blue, RoundedCornerShape(14.dp))
                                    )
                                }
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(24.dp)
                                        .background(
                                            if (checked) WbColors.Blue else Color(0x400F1219),
                                            CircleShape,
                                        )
                                        .border(2.dp, Color.White.copy(alpha = 0.92f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (checked) {
                                        WbIconView(WbIcon.Check, Modifier.size(13.dp), tint = Color.White)
                                    }
                                }
                            } else if (isFav) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(25.dp)
                                        .background(Color(0x75101319), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WbIconView(WbIcon.Heart, Modifier.size(13.dp), tint = Color(0xFFFFCF2E), filled = true)
                                }
                            }
                        }
                    }
                }
                if (visibleItems.size < filteredItems.size || nextBefore != null) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "gallery-more") {
                        Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                            WbButton(
                                onClick = {
                                    when {
                                        visibleItems.size < filteredItems.size -> visibleCount += GALLERY_PAGE
                                        nextBefore != null -> loadMoreFromServer()
                                    }
                                },
                                enabled = !loadingMore,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        loadingMore -> "加载中…"
                                        visibleItems.size < filteredItems.size ->
                                            "加载更多作品（还有 ${filteredItems.size - visibleItems.size} 张）"
                                        else -> "加载更早的作品"
                                    },
                                    color = WbColors.InkSoft,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (selecting) {
            val allSelected = visibleItems.isNotEmpty() && visibleItems.all { favKey(it.image) in selected }
            CompositionLocalProvider(LocalWbBackdrop provides galleryBackdrop) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .wbLiquidGlass(RoundedCornerShape(34.dp), elevation = 18.dp, strong = true)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectAction(
                    icon = WbIcon.Check,
                    label = if (allSelected) "全不选" else "全选",
                    modifier = Modifier.weight(1f),
                    enabled = visibleItems.isNotEmpty(),
                    onClick = {
                        selected = if (allSelected) emptySet()
                        else visibleItems.map { favKey(it.image) }.toSet()
                    },
                )
                GalleryBarDivider()
                SelectAction(
                    icon = WbIcon.Heart,
                    label = "收藏",
                    modifier = Modifier.weight(1f),
                    enabled = selected.isNotEmpty() && !batchBusy,
                    onClick = { batchFavorite() },
                )
                GalleryBarDivider()
                SelectAction(
                    icon = WbIcon.Download,
                    label = batchProgress?.let { (done, total) -> "$done/$total" } ?: "保存",
                    modifier = Modifier.weight(1f),
                    enabled = selected.isNotEmpty() && !batchBusy,
                    onClick = { batchDownload() },
                )
                GalleryBarDivider()
                SelectAction(
                    icon = WbIcon.Share,
                    label = if (batchProgress != null && batchBusy) batchProgress?.let { (done, total) -> "$done/$total" } ?: "分享" else "分享",
                    modifier = Modifier.weight(1f),
                    enabled = selected.isNotEmpty() && !batchBusy,
                    onClick = { batchShare() },
                )
                GalleryBarDivider()
                SelectAction(
                    icon = WbIcon.Trash,
                    label = "删除",
                    modifier = Modifier.weight(1f),
                    danger = true,
                    enabled = selected.isNotEmpty() && !batchBusy,
                    onClick = {
                        val images = allItems.filter { favKey(it.image) in selected }.map { it.image }
                        if (images.isNotEmpty()) confirmDelete = images
                    },
                )
            }
            }
        }
    }

    viewer?.let { item ->
        val viewerItems = remember(filteredItems) { filteredItems }
        GalleryViewer(
            api = api,
            items = viewerItems.ifEmpty { allItems },
            startIndex = remember(item, filteredItems) {
                filteredItems.indexOf(item).takeIf { it >= 0 } ?: allItems.indexOf(item).coerceAtLeast(0)
            },
            favorites = favorites,
            onFavorites = { favorites = it; WorkbenchStore.updateFavorites(it) },
            onClose = { viewer = null },
            onDelete = { image -> confirmDelete = listOf(image) },
            onReuseParams = {
                if (item.run.templateId.isNotBlank()) {
                    // 明确点击「复用参数」才写入草稿并进入表单；提交/取消不会自动回填旧提示词。
                    WorkbenchStore.saveDraft(
                        templateId = item.run.templateId,
                        values = item.run.params,
                        randomSeeds = emptyMap(),
                        batch = 1,
                        pro = false,
                    )
                    viewer = null
                    onOpenTemplate(item.run.templateId, item.run.templateName)
                    Toast.makeText(context, "已带入上次参数", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    confirmDelete?.let { images ->
        WbDialog(
            title = if (images.size == 1) "删除这张图片？" else "删除 ${images.size} 张图片？",
            message = "删除后不可恢复。",
            confirmLabel = "删除",
            danger = true,
            onConfirm = { applyDelete(images) },
            onDismiss = { confirmDelete = null },
        )
    }
}

/* ───────────────────────── 看图器（深色沉浸） ───────────────────────── */

@Composable
internal fun GalleryViewer(
    api: WorkbenchApi,
    items: List<GalleryItem>,
    startIndex: Int,
    favorites: Set<String>,
    onFavorites: (Set<String>) -> Unit,
    onClose: () -> Unit,
    onDelete: ((ImageRef) -> Unit)? = null,
    onReuseParams: (() -> Unit)? = null,
) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = startIndex.coerceIn(0, items.lastIndex),
        pageCount = { items.size },
    )
    var infoOpen by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var viewerSnackbar by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var zoomed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val page = pagerState.currentPage.coerceIn(0, items.lastIndex)
    val item = items[page]
    val image = item.image
    val run = item.run
    val key = favKey(image)
    val isFav = key in favorites

    val imageLoader = LocalContext.current.imageLoader
    val prefetched = remember { mutableSetOf<String>() }
    val latestFavorites = rememberUpdatedState(favorites)
    val latestOnFavorites = rememberUpdatedState(onFavorites)
    val pendingFavoriteKeys = remember { mutableSetOf<String>() }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { settled ->
            listOfNotNull(items.getOrNull(settled - 2), items.getOrNull(settled + 2)).forEach { target ->
                val url = api.imageUrl(target.image, 360)
                if (!prefetched.add(url)) return@forEach
                imageLoader.enqueue(
                    coil.request.ImageRequest.Builder(context)
                        .data(url)
                        .apply { api.authHeaders().forEach { (header, value) -> addHeader(header, value) } }
                        .build(),
                )
            }
        }
    }

    LaunchedEffect(page) {
        zoomed = false
        infoOpen = false
        showMore = false
    }

    fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    fun showUndo(message: String, action: () -> Unit) {
        viewerSnackbar = message to action
    }

    LaunchedEffect(viewerSnackbar) {
        val current = viewerSnackbar
        if (current != null) {
            delay(4000)
            if (viewerSnackbar === current) viewerSnackbar = null
        }
    }

    fun copyText(text: String, label: String) {
        if (text.isBlank()) {
            toast("这张图没有记录$label")
        } else {
            val previous = clipboard.getText()
            clipboard.setText(AnnotatedString(text))
            showUndo("已复制$label") {
                if (previous != null) clipboard.setText(previous) else clipboard.setText(AnnotatedString(""))
            }
        }
    }

    fun shareImage() {
        if (sharing) return
        sharing = true
        scope.launch {
            try {
                val bytes = api.download(image)
                val safeName = image.filename.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "workbench.png" }
                val file = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                    val target = File(dir, safeName)
                    target.writeBytes(bytes)
                    // 只保留最近一次分享的文件，避免缓存目录无限增长
                    dir.listFiles()?.forEach { old -> if (old.name != target.name) runCatching { old.delete() } }
                    target
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "分享图片"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("分享失败：${e.message}")
            } finally {
                sharing = false
            }
        }
    }

    fun toggleFavorite() {
        val currentKey = key
        if (!pendingFavoriteKeys.add(currentKey)) return
        val currentFavorites = latestFavorites.value
        val want = currentKey !in currentFavorites
        latestOnFavorites.value(if (want) currentFavorites + currentKey else currentFavorites - currentKey)
        scope.launch {
            try {
                val on = api.toggleFavorite(image, want)
                val latest = latestFavorites.value
                latestOnFavorites.value(if (on) latest + currentKey else latest - currentKey)
                showUndo(if (on) "已收藏" else "已取消收藏") { toggleFavorite() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 只回滚当前这张图：按最新集合做函数式更新，避免旧闭包覆盖期间对其它图的收藏。
                val latest = latestFavorites.value
                latestOnFavorites.value(if (want) latest - currentKey else latest + currentKey)
                toast("收藏失败：${e.message}")
            } finally {
                pendingFavoriteKeys.remove(currentKey)
            }
        }
    }

    val templateStillPublished = run.templateId.isNotBlank() &&
        (WorkbenchStore.templates?.any { it.id == run.templateId } != false)

    fun saveToGallery() {
        if (downloading) return
        downloading = true
        scope.launch {
            try {
                val bytes = api.download(image)
                val savedUri = saveImageToGallery(context, bytes, image.filename)
                showUndo("已保存到相册") {
                    scope.launch(Dispatchers.IO) {
                        runCatching { context.contentResolver.delete(savedUri, null, null) }
                    }
                }
            } catch (e: Exception) {
                toast("保存失败：${e.message}")
            } finally {
                downloading = false
            }
        }
    }

    fun againRun() {
        if (busy || !templateStillPublished) return
        busy = true
        scope.launch {
            try {
                val startedAt = System.currentTimeMillis()
                val newRunId = api.generate(run.templateId, run.params.withoutSeeds(), 1, varySeed = true)
                WorkbenchStore.saveActiveRun(newRunId, run.templateId, startedAt, run.prompt)
                GenerationIslandService.startForRun(
                    context,
                    newRunId,
                    run.templateName,
                    startedAt,
                    1,
                )
                runCatching { RunMonitor.refreshNow() }
                toast("已提交 1 张")
            } catch (e: Exception) {
                toast("提交失败：${e.message}")
            } finally {
                busy = false
            }
        }
    }

    fun reuseParams() {
        if (templateStillPublished && !busy) onReuseParams?.invoke()
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize().background(Color(0xFF09090B))) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                // 顶部：圆形玻璃返回 + 居中序号/模板名 + 圆形玻璃更多
                Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp)) {
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .size(40.dp)
                            .background(Color(0x991A1A1F), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClose)
                            .semantics { contentDescription = "返回" },
                        contentAlignment = Alignment.Center,
                    ) {
                        WbIconView(WbIcon.ArrowLeft, Modifier.size(20.dp), tint = Color.White)
                    }
                    Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "${page + 1} / ${items.size}",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.9f),
                        )
                        Text(
                            run.templateName.ifBlank { "未命名工作流" },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = Color.White.copy(alpha = 0.55f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp),
                        )
                    }
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .size(40.dp)
                            .background(Color(0x991A1A1F), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                            .clickable(interactionSource = null, indication = null, role = Role.Button) { showMore = true }
                            .semantics { contentDescription = "更多操作" },
                        contentAlignment = Alignment.Center,
                    ) {
                        WbIconView(WbIcon.More, Modifier.size(20.dp), tint = Color.White)
                    }
                }

                // 图片区：左右滑动 / 双指缩放 / 两侧箭头
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(0xFF0E0E11)),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.foundation.pager.HorizontalPager(
                        state = pagerState,
                        userScrollEnabled = !zoomed,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
                        pageSpacing = 12.dp,
                        beyondViewportPageCount = 1,
                    ) { index ->
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFF111114)),
                        ) {
                            ZoomableImage(
                                api = api,
                                image = items[index].image,
                                contentDescription = items[index].run.templateName.ifBlank { items[index].image.filename },
                                onScaleChanged = { scale -> zoomed = scale > 1.01f },
                            )
                        }
                    }
                    if (items.size > 1) {
                        ViewerNavButton(
                            icon = WbIcon.ChevronRight,
                            left = true,
                            contentDescription = "上一张",
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 22.dp),
                            onClick = {
                                scope.launch {
                                    pagerState.animateScrollToPage((page - 1).mod(items.size))
                                }
                            },
                        )
                        ViewerNavButton(
                            icon = WbIcon.ChevronRight,
                            left = false,
                            contentDescription = "下一张",
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 22.dp),
                            onClick = {
                                scope.launch {
                                    pagerState.animateScrollToPage((page + 1) % items.size)
                                }
                            },
                        )
                    }
                }

                // 底部信息面板（可展开/收起）：看图器始终是深色场景，面板固定深色，不跟随浅色主题
                val panelShape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .clip(panelShape)
                        .background(Color(0xF0141418))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), panelShape)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 6.dp)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.24f)),
                    )
                    viewerSnackbar?.let { (message, action) ->
                        WbSnackbar(
                            message = message,
                            actionLabel = "撤销",
                            onAction = {
                                action()
                                viewerSnackbar = null
                            },
                        )
                        Spacer(Modifier.height(9.dp))
                    }
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                run.templateName.ifBlank { "未命名工作流" },
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "${formatTime(run.createdAt)} · ${image.filename}" + if (isFav) " · 已收藏" else "",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.56f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!infoOpen) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    run.prompt.ifBlank { "（没有正向提示词）" },
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                    color = Color.White.copy(alpha = 0.56f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(
                            Modifier
                                .heightIn(min = 36.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.09f))
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    infoOpen = !infoOpen
                                }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            WbIconView(
                                WbIcon.ChevronDown,
                                Modifier.size(14.dp).graphicsLayer { rotationZ = if (infoOpen) 0f else 180f },
                                tint = Color.White.copy(alpha = 0.82f),
                            )
                            Text(
                                if (infoOpen) "收起" else "详情",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.86f),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    // V3 五个主操作：收藏 / 保存 / 分享 / 再来一张 / 复用参数
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ViewerAction(
                            icon = WbIcon.Heart,
                            label = if (isFav) "已收藏" else "收藏",
                            modifier = Modifier.weight(1f),
                            tint = if (isFav) Color(0xFFFFCF2E) else Color.White,
                            filled = isFav,
                            onClick = { toggleFavorite() },
                        )
                        ViewerAction(
                            icon = WbIcon.Download,
                            label = if (downloading) "保存中…" else "保存",
                            modifier = Modifier.weight(1f),
                            onClick = { saveToGallery() },
                        )
                        ViewerAction(
                            icon = WbIcon.Share,
                            label = if (sharing) "准备中…" else "分享",
                            modifier = Modifier.weight(1f),
                            onClick = { shareImage() },
                        )
                        ViewerAction(
                            icon = WbIcon.Sparkles,
                            label = if (busy) "提交中…" else "再来一张",
                            modifier = Modifier.weight(1f),
                            tint = if (templateStillPublished) Color.White else Color.White.copy(alpha = 0.38f),
                            onClick = { againRun() },
                        )
                        ViewerAction(
                            icon = WbIcon.Edit,
                            label = "复用参数",
                            modifier = Modifier.weight(1f),
                            tint = if (templateStillPublished) Color(0xFF8CC4FF) else Color.White.copy(alpha = 0.38f),
                            onClick = { reuseParams() },
                        )
                    }
                    // App 保留项：复制提示词 / 删除（V3 HTML 放在更多/详情里）
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.07f))
                                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                    copyText(run.prompt, "提示词")
                                }
                                .padding(horizontal = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            WbIconView(WbIcon.Copy, Modifier.size(14.dp), tint = Color.White.copy(alpha = 0.82f))
                            Text(
                                "复制提示词",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.86f),
                            )
                        }
                        if (onDelete != null) {
                            Row(
                                Modifier
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0x26FF5B50))
                                    .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                        onDelete.invoke(image)
                                    }
                                    .padding(horizontal = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                WbIconView(WbIcon.Trash, Modifier.size(14.dp), tint = Color(0xFFFF8078))
                                Text(
                                    "删除",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFFF8078),
                                )
                            }
                        }
                    }
                    if (infoOpen) {
                        Spacer(Modifier.height(12.dp))
                        ViewerInfoLabel("工作流与时间")
                        Text(
                            "${run.templateName.ifBlank { "未命名工作流" }} · ${formatTime(run.createdAt)} · ${image.filename}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                            color = Color.White.copy(alpha = 0.82f),
                        )
                        Spacer(Modifier.height(11.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ViewerInfoLabel("正向提示词", Modifier.weight(1f))
                            ViewerMiniButton("复制", onClick = { copyText(run.prompt, "正向提示词") })
                        }
                        Spacer(Modifier.height(4.dp))
                        SelectionContainerText(run.prompt.ifBlank { "（没有正向提示词）" })
                        Spacer(Modifier.height(11.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ViewerInfoLabel("反向提示词", Modifier.weight(1f))
                            ViewerMiniButton("复制", onClick = { copyText(run.negative, "反向提示词") })
                        }
                        Spacer(Modifier.height(4.dp))
                        SelectionContainerText(run.negative.ifBlank { "（无）" })
                        val paramRows = rememberedViewerParams(run)
                        if (paramRows.isNotEmpty()) {
                            Spacer(Modifier.height(11.dp))
                            ViewerInfoLabel("生成参数")
                            Spacer(Modifier.height(4.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                paramRows.forEach { (label, value) ->
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            label,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                            color = Color.White.copy(alpha = 0.56f),
                                            modifier = Modifier.width(92.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        SelectionContainerText(value, maxLines = 3)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(11.dp))
                        ViewerInfoLabel("操作提示")
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "左右滑动或箭头切换 · 双击放大",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                            color = Color.White.copy(alpha = 0.5f),
                        )
                    }
                }
            }

            // 更多操作面板
            if (showMore) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable(interactionSource = null, indication = null) { showMore = false },
                )
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .background(WbColors.Sheet)
                        .navigationBarsPadding()
                        .clickable(interactionSource = null, indication = null) {}
                        .padding(horizontal = 20.dp)
                        .padding(top = 14.dp, bottom = 18.dp),
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 10.dp)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(WbColors.Handle),
                    )
                    Text(
                        "更多操作",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                        fontWeight = FontWeight.Bold,
                        color = WbColors.Ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    ViewerMoreRow(WbIcon.Share, "分享图片") { showMore = false; shareImage() }
                    ViewerMoreRow(WbIcon.Copy, "复制正向提示词") { showMore = false; copyText(run.prompt, "正向提示词") }
                    ViewerMoreRow(WbIcon.Edit, "复用参数", "带入对应工作流表单") { showMore = false; reuseParams() }
                    ViewerMoreRow(WbIcon.Download, "保存到相册") { showMore = false; saveToGallery() }
                    ViewerMoreRow(WbIcon.Info, "展开详情信息") { showMore = false; infoOpen = true }
                }
            }
        }
    }
}

@Composable
private fun ViewerInfoLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, letterSpacing = 0.4.sp),
        fontWeight = FontWeight.Bold,
        color = Color.White.copy(alpha = 0.5f),
        modifier = modifier,
    )
}

@Composable
private fun ViewerMoreRow(
    icon: WbIcon,
    label: String,
    sub: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(WbColors.Fill),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(icon, Modifier.size(17.dp), tint = WbColors.Ink)
        }
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = WbColors.Ink,
                maxLines = 1,
            )
            if (sub != null) {
                Text(
                    sub,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = WbColors.InkSoft,
                    maxLines = 1,
                )
            }
        }
        WbIconView(WbIcon.ChevronRight, Modifier.size(15.dp), tint = WbColors.InkFaint)
    }
}

@Composable
private fun SelectionContainerText(text: String, maxLines: Int = Int.MAX_VALUE) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
            color = Color.White.copy(alpha = 0.82f),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun rememberedViewerParams(run: GalleryRun): List<Pair<String, String>> {
    val skip = setOf("prompt", "positive", "negative", "prompt_positive", "prompt_negative")
    return run.params.entries.mapNotNull { (key, value) ->
        val lower = key.lowercase()
        if (lower in skip || lower.contains("prompt") || lower.contains("negative")) return@mapNotNull null
        val text = when (value) {
            null -> ""
            org.json.JSONObject.NULL -> ""
            is Boolean -> if (value) "开启" else "关闭"
            is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else "%.2f".format(value)
            is Float -> "%.2f".format(value)
            else -> value.toString()
        }.trim()
        if (text.isBlank()) return@mapNotNull null
        key to text.take(120)
    }.take(12)
}

@Composable
private fun GallerySkeleton() {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                WbSkeleton(Modifier.width(120.dp).height(30.dp), RoundedCornerShape(10.dp))
                WbSkeleton(Modifier.width(160.dp).height(13.dp), RoundedCornerShape(6.dp))
            }
            WbSkeleton(Modifier.size(40.dp), CircleShape)
        }
        WbSkeleton(Modifier.fillMaxWidth().height(40.dp), RoundedCornerShape(12.dp))
        repeat(4) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(3) {
                    WbSkeleton(Modifier.weight(1f).aspectRatio(1f), RoundedCornerShape(14.dp))
                }
            }
        }
    }
}

@Composable
private fun ViewerNavButton(
    icon: WbIcon,
    left: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(44.dp)
            .background(Color(0x8F0F0F12), CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer { rotationZ = if (left) 180f else 0f }) {
            WbIconView(icon, Modifier.size(22.dp), tint = Color.White)
        }
    }
}

@Composable
private fun ViewerMiniButton(label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.11f))
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        WbIconView(WbIcon.Copy, Modifier.size(12.dp), tint = Color.White)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.Medium,
            color = Color.White,
        )
    }
}

@Composable
private fun ViewerAction(
    icon: WbIcon,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    filled: Boolean = false,
) {
    Column(
        modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.075f))
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WbIconView(icon, Modifier.size(19.dp), tint = tint, filled = filled)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
        )
    }
}

/** 可双指缩放/拖动、双击复位的图片（缩放时不翻页）。 */
@Composable
private fun ZoomableImage(
    api: WorkbenchApi,
    image: ImageRef,
    contentDescription: String?,
    onScaleChanged: (Float) -> Unit,
) {
    var scale by remember(image) { mutableFloatStateOf(1f) }
    var offset by remember(image) { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val zoomState by rememberUpdatedState(scale)
    val offsetState by rememberUpdatedState(offset)
    LaunchedEffect(scale) { onScaleChanged(scale) }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(image) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                val newScale = (zoomState * zoomChange).coerceIn(1f, 5f)
                                val maxX = (boxSize.width * (newScale - 1f)) / 2f
                                val maxY = (boxSize.height * (newScale - 1f)) / 2f
                                val newOffset = if (newScale <= 1.001f) {
                                    Offset.Zero
                                } else {
                                    Offset(
                                        (offsetState.x + panChange.x).coerceIn(-maxX, maxX),
                                        (offsetState.y + panChange.y).coerceIn(-maxY, maxY),
                                    )
                                }
                                scale = newScale
                                offset = newOffset
                                event.changes.forEach { it.consume() }
                            }
                        } else if (zoomState > 1.01f) {
                            val panChange = event.calculatePan()
                            if (panChange != Offset.Zero) {
                                val maxX = (boxSize.width * (zoomState - 1f)) / 2f
                                val maxY = (boxSize.height * (zoomState - 1f)) / 2f
                                offset = Offset(
                                    (offsetState.x + panChange.x).coerceIn(-maxX, maxX),
                                    (offsetState.y + panChange.y).coerceIn(-maxY, maxY),
                                )
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(image) {
                detectTapGestures(
                    onDoubleTap = {
                        if (zoomState > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            contentAlignment = Alignment.Center,
        ) {
            AuthedImage(
                api = api,
                image = image,
                width = 360,
                contentScale = ContentScale.Fit,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
            )
            ViewerImage(
                api = api,
                image = image,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
