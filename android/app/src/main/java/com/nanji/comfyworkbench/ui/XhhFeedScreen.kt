package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.XhhPost
import com.nanji.comfyworkbench.data.xhhFeedOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 小黑盒提示词推荐页：只展示自动筛出的 AI 生图提示词相关帖子，支持无限流加载；
 * 点击帖子后自动识别正向 / 反向提示词。首次进入必须先登录小黑盒。
 */
@Composable
internal fun XhhFeedScreen(
    api: WorkbenchApi,
    isAdmin: Boolean,
    onBack: () -> Unit,
    onOpenTemplate: ((String, String) -> Unit)? = null,
) {
    var loggedIn by remember { mutableStateOf<Boolean?>(null) }
    var showLogin by remember { mutableStateOf(false) }
    var sessionExpired by remember { mutableStateOf(false) }
    var posts by remember { mutableStateOf<List<XhhPost>>(emptyList()) }
    var cursor by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorFromReset by remember { mutableStateOf(false) }
    var selectedPost by remember { mutableStateOf<XhhPost?>(null) }
    var statusCheck by remember { mutableStateOf(0) }
    var requestGeneration by remember { mutableStateOf(0) }
    val seenIds = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    fun loadFeed(reset: Boolean) {
        if (reset) {
            if (loading) return
        } else {
            if (loading || loadingMore || !hasMore || cursor.isBlank()) return
        }
        val generation = requestGeneration + 1
        requestGeneration = generation
        if (reset) {
            loading = true
            loadingMore = false
        } else {
            loadingMore = true
        }
        error = null
        errorFromReset = false
        scope.launch {
            try {
                val page = api.xhhFeed(cursor = if (reset) null else cursor, limit = 12)
                if (generation != requestGeneration) return@launch
                if (reset) {
                    seenIds.clear()
                    page.posts.forEach { seenIds.add(it.id) }
                    posts = page.posts.sortedWith(xhhFeedOrder)
                    cursor = page.cursor
                    // 空首页或空游标视为没有更多，避免自动加载空转
                    hasMore = page.hasMore && page.posts.isNotEmpty() && page.cursor.isNotBlank()
                } else {
                    val fresh = page.posts.filter { seenIds.add(it.id) }
                    if (fresh.isEmpty()) {
                        // 空页或全是重复旧帖：立即停止自动加载，等待用户刷新
                        hasMore = false
                    } else {
                        // 服务端按「时间倒序 + id 升序」做跨页单调分页；追加即可，
                        // 不能再对整表重排，否则后续页回来的旧帖会改变前面已展示顺序。
                        posts = posts + fresh
                        cursor = page.cursor
                        hasMore = page.hasMore && page.cursor.isNotBlank()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != requestGeneration) return@launch
                val apiError = e as? ApiException
                if (apiError?.errorCode == "need_login" || apiError?.errorCode == "captcha") {
                    // 登录过期时不丢已加载列表、不重置滚动位置：保留内容并显示内联重登提示；
                    // 首次进入还没内容时才退回登录门禁。
                    sessionExpired = true
                    error = null
                    errorFromReset = false
                    if (posts.isEmpty()) {
                        loggedIn = false
                        showLogin = false
                    }
                } else {
                    error = e.message ?: "读取小黑盒推荐失败"
                    errorFromReset = reset
                }
            } finally {
                if (generation == requestGeneration) {
                    if (reset) loading = false else loadingMore = false
                }
            }
        }
    }

    // 登录状态检查可重试：statusCheck 变化时重新执行，而不是只改 loggedIn 导致永久“正在检查…”。
    LaunchedEffect(statusCheck) {
        loggedIn = null
        showLogin = false
        error = null
        sessionExpired = false
        val status = runCatching { api.xhhStatus() }
        status.onSuccess { ok ->
            loggedIn = ok
            if (ok) {
                loadFeed(true)
            } else {
                showLogin = true
            }
        }.onFailure {
            loggedIn = false
            error = "检查小黑盒登录状态失败：${it.message ?: "网络错误"}"
        }
    }

    // 只跟随 loggedIn 启动/停止滚动监听，避免 loadingMore/hasMore 变化导致 effect 重启并立刻再次触发加载。
    LaunchedEffect(loggedIn) {
        if (loggedIn != true) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo }.collect { info ->
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (
                error == null && !sessionExpired && !loading && !loadingMore && hasMore &&
                info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
            ) {
                loadFeed(false)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            IosNavBar(
                title = "小黑盒提示词",
                onBack = onBack,
                trailing = {
                    NavTextButton(
                        text = if (loading) "刷新中" else "刷新",
                        enabled = loggedIn == true && !loading,
                        onClick = { loadFeed(true) },
                    )
                },
            )
            when {
                loggedIn == null -> XhhFeedSkeleton()
                loggedIn == false && posts.isEmpty() -> Column(Modifier.fillMaxSize()) {
                    if (error != null) {
                        EmptyState(
                            icon = WbIcon.Info,
                            title = "读取失败",
                            message = error.orEmpty(),
                            actionLabel = "重试",
                            onAction = {
                                statusCheck += 1
                            },
                        )
                    } else {
                        EmptyState(
                            icon = WbIcon.Lock,
                            title = if (sessionExpired) "小黑盒登录已失效" else "先登录小黑盒",
                            message = if (sessionExpired) "登录后继续浏览 AI 生图提示词推荐。" else "首次使用需要登录小黑盒账号，登录后即可浏览 AI 生图提示词推荐。",
                            actionLabel = if (sessionExpired) "重新登录" else "登录小黑盒",
                            onAction = { showLogin = true },
                        )
                    }
                }
                posts.isEmpty() && loading -> XhhFeedSkeleton()
                posts.isEmpty() && error != null -> EmptyState(
                    icon = WbIcon.Info,
                    title = "读取小黑盒推荐失败",
                    message = error.orEmpty(),
                    actionLabel = "重试",
                    onAction = { loadFeed(true) },
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "xhh-feed-intro") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WbIconView(WbIcon.Sparkles, Modifier.size(15.dp), tint = WbColors.Blue)
                            Text(
                                "AI 生图提示词 · 点开帖子自动识别正反向提示词",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                color = WbColors.InkSoft,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (sessionExpired) {
                        item(key = "xhh-feed-expired") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(WbColors.OrangeSoft, RoundedCornerShape(16.dp))
                                    .border(1.dp, WbColors.Warn.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WbIconView(WbIcon.Lock, Modifier.size(16.dp), tint = WbColors.WarnInk)
                                Text(
                                    "小黑盒登录已失效，已保留当前浏览位置",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    fontWeight = FontWeight.SemiBold,
                                    color = WbColors.WarnInk,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(
                                    Modifier
                                        .heightIn(min = 36.dp)
                                        .background(WbColors.Surface.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                                        .clickable(interactionSource = null, indication = null) { showLogin = true }
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "重新登录",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = WbColors.WarnInk,
                                    )
                                }
                            }
                        }
                    }
                    items(posts, key = { it.id }) { post ->
                        XhhFeedCard(post) { selectedPost = post }
                    }
                    item(key = "xhh-feed-footer") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                loadingMore -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在加载更多…", style = MaterialTheme.typography.labelSmall, color = WbColors.InkSoft)
                                }
                                error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(error.orEmpty(), style = MaterialTheme.typography.labelSmall, color = WbColors.Danger, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.width(8.dp))
                                    MiniButton("重试", onClick = { loadFeed(errorFromReset) })
                                }
                                loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = WbColors.Blue)
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在刷新推荐…", style = MaterialTheme.typography.labelSmall, color = WbColors.InkSoft)
                                }
                                !hasMore -> Text("暂时没有更多了", style = MaterialTheme.typography.labelSmall, color = WbColors.InkFaint)
                                else -> Text("上滑加载更多", style = MaterialTheme.typography.labelSmall, color = WbColors.InkFaint)
                            }
                        }
                    }
                }
            }
        }
    }

    selectedPost?.let { post ->
        XhhPostExtractSheet(
            api = api,
            post = post,
            isAdmin = isAdmin,
            templates = WorkbenchStore.templates.orEmpty(),
            onOpenTemplate = onOpenTemplate,
            onDismiss = { selectedPost = null },
            onNeedLogin = {
                selectedPost = null
                sessionExpired = true
                showLogin = true
            },
        )
    }

    if (showLogin) {
        XhhLoginSheet(
            api = api,
            force = false,
            onLoggedIn = {
                showLogin = false
                loggedIn = true
                error = null
                sessionExpired = false
                // 过期重登保留已加载内容与滚动位置，只续拉下一页；首次登录才从第一页开始。
                if (posts.isEmpty()) loadFeed(true) else loadFeed(false)
            },
            onDismiss = { showLogin = false },
        )
    }
}

@Composable
private fun XhhFeedSkeleton() {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        WbSkeleton(Modifier.width(220.dp).height(13.dp), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
        repeat(4) { WbSkeletonCard(height = 112.dp) }
    }
}

@Composable
private fun XhhFeedCard(post: XhhPost, onClick: () -> Unit) {
    WbCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    post.title.trim().ifBlank { "小黑盒帖子" },
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.5.sp, lineHeight = 20.sp),
                    fontWeight = FontWeight.Bold,
                    color = WbColors.Ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (post.topics.isNotEmpty()) {
                        IosPill(post.topics.first(), WbColors.BlueDeep, WbColors.BlueSoft)
                    }
                    Text(
                        post.author.ifBlank { "小黑盒用户" },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (post.createdAt > 0) {
                        Text(
                            timeAgo(post.createdAt.toDouble()),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkFaint,
                            maxLines = 1,
                        )
                    }
                }
            }
            Box(
                Modifier
                    .size(30.dp)
                    .background(WbColors.BlueSoft, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.ChevronRight, Modifier.size(15.dp), tint = WbColors.Blue)
            }
        }
        if (post.description.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                post.description,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = WbColors.InkSoft,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
