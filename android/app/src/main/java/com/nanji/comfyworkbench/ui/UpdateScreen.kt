package com.nanji.comfyworkbench.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.BuildConfig
import com.nanji.comfyworkbench.data.ApkDownloadManager
import com.nanji.comfyworkbench.data.GitHubReleaseLog
import com.nanji.comfyworkbench.data.GitHubReleaseLogs
import com.nanji.comfyworkbench.data.UpdateInfo
import java.io.File

/** 更新检查的结果状态；由 AppRoot 持有，离开更新页再回来不会丢。 */
internal sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val checkedAt: Long) : UpdateUiState
    data class Available(val info: UpdateInfo, val checkedAt: Long) : UpdateUiState
    data class Failed(val message: String, val checkedAt: Long) : UpdateUiState
}

/** 下载/安装任务的瞬时状态。 */
internal data class UpdateDownloadState(
    val running: Boolean = false,
    val progress: ApkDownloadManager.Progress = ApkDownloadManager.Progress(),
    val downloadedFile: File? = null,
    val installRequested: Boolean = false,
    val error: String? = null,
    val fileName: String? = null,
)

private enum class ChangelogMode { CURRENT, HISTORY }

@Composable
internal fun UpdateScreen(
    state: UpdateUiState,
    download: UpdateDownloadState,
    autoCheck: Boolean,
    onAutoCheckChange: (Boolean) -> Unit,
    onCheck: () -> Unit,
    onDownloadOrInstall: () -> Unit,
    onBack: () -> Unit,
) {
    var mode by remember { mutableStateOf<ChangelogMode?>(null) }
    var releases by remember { mutableStateOf<List<GitHubReleaseLog>?>(null) }
    var historyLoading by remember { mutableStateOf(false) }
    var historyFailed by remember { mutableStateOf(false) }
    var historyReload by remember { mutableStateOf(0) }

    BackHandler(enabled = mode != null) { mode = null }

    // 每次进入更新页都重新检查一次，避免沿用启动时的旧版本结果（刚发布的新版本也能立刻发现）
    LaunchedEffect(Unit) {
        onCheck()
    }

    LaunchedEffect(mode, historyReload) {
        if (mode == ChangelogMode.HISTORY && releases == null && !historyLoading) {
            historyLoading = true
            historyFailed = false
            try {
                GitHubReleaseLogs.fetch()
                    .onSuccess { releases = it }
                    .onFailure { historyFailed = true }
            } finally {
                historyLoading = false
            }
        }
    }

    val currentMode = mode
    if (currentMode == null) {
        UpdateMainPage(
            state = state,
            download = download,
            autoCheck = autoCheck,
            onAutoCheckChange = onAutoCheckChange,
            onCheck = onCheck,
            onDownloadOrInstall = onDownloadOrInstall,
            onOpenCurrentLog = { mode = ChangelogMode.CURRENT },
            onOpenHistory = { mode = ChangelogMode.HISTORY },
            onBack = onBack,
        )
    } else {
        ChangelogPage(
            history = currentMode == ChangelogMode.HISTORY,
            state = state,
            releases = releases,
            loading = historyLoading,
            failed = historyFailed,
            onRetry = {
                releases = null
                historyFailed = false
                historyReload += 1
            },
            onBack = { mode = null },
        )
    }
}

@Composable
private fun UpdateMainPage(
    state: UpdateUiState,
    download: UpdateDownloadState,
    autoCheck: Boolean,
    onAutoCheckChange: (Boolean) -> Unit,
    onCheck: () -> Unit,
    onDownloadOrInstall: () -> Unit,
    onOpenCurrentLog: () -> Unit,
    onOpenHistory: () -> Unit,
    onBack: () -> Unit,
) {
    val available = (state as? UpdateUiState.Available)?.info
    val checking = state is UpdateUiState.Checking
    val busy = checking || download.running || download.installRequested

    val title = when (state) {
        UpdateUiState.Idle -> "检查更新"
        UpdateUiState.Checking -> "正在检查更新…"
        is UpdateUiState.UpToDate -> "已是最新版本"
        is UpdateUiState.Available -> "发现新版本 ${state.info.versionName}"
        is UpdateUiState.Failed -> "检查更新失败"
    }
    val subtitle = when (state) {
        UpdateUiState.Idle -> "从 GitHub 获取最新版本"
        UpdateUiState.Checking -> "正在获取版本信息"
        is UpdateUiState.UpToDate -> "当前版本 ${BuildConfig.VERSION_NAME}"
        is UpdateUiState.Available -> listOf(
            state.info.updateDate.takeIf { it.isNotBlank() },
            "版本 ${state.info.versionCode}",
        ).filterNotNull().joinToString(" · ")
        is UpdateUiState.Failed -> state.message
    }
    val primaryLabel = when {
        download.installRequested -> "正在打开安装器…"
        download.running -> "下载中 ${download.progress.percentage}%"
        available != null && download.downloadedFile != null -> "安装更新"
        available != null -> "下载并安装 ${available.versionName}"
        checking -> "检查中…"
        state is UpdateUiState.Failed -> "重试"
        else -> "检查更新"
    }

    Column(Modifier.fillMaxSize()) {
        IosNavBar(title = "软件更新", backLabel = "我的", onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        ) {
            SettingsGroup(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF65BEFF), GlassColors.Blue, Color(0xFF5559EA))
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassIconView(GlassIcon.Sparkles, Modifier.size(26.dp), tint = Color.White)
                    }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "像素光束",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                            fontWeight = FontWeight.Bold,
                            color = GlassColors.Ink,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "当前版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = GlassColors.InkSoft,
                        )
                    }
                    when (state) {
                        UpdateUiState.Checking -> IosPill("检查中", GlassColors.BlueDeep, GlassColors.BlueSoft)
                        is UpdateUiState.Available -> IosPill("可更新", GlassColors.BlueDeep, GlassColors.BlueSoft)
                        is UpdateUiState.UpToDate -> IosPill("已是最新", GlassColors.OkInk, GlassColors.GreenSoft)
                        is UpdateUiState.Failed -> IosPill("失败", GlassColors.WarnInk, GlassColors.OrangeSoft)
                        UpdateUiState.Idle -> Unit
                    }
                }
            }

            GlassSectionLabel("更新")
            GlassCard(Modifier.fillMaxWidth()) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                    fontWeight = FontWeight.Bold,
                    color = GlassColors.Ink,
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    color = if (state is UpdateUiState.Failed) GlassColors.Warn else GlassColors.InkSoft,
                )

                if (!download.error.isNullOrBlank()) {
                    Spacer(Modifier.height(9.dp))
                    Text(
                        download.error,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = GlassColors.Danger,
                    )
                }

                if (download.running) {
                    Spacer(Modifier.height(14.dp))
                    val fraction = (download.progress.percentage / 100f).coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(9.dp)
                            .clip(RoundedCornerShape(50))
                            .background(GlassColors.Surface3),
                    ) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fraction)
                                .clip(RoundedCornerShape(50))
                                .background(GlassColors.Blue),
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "下载中 ${download.progress.percentText} · ${download.progress.sizeText}",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = GlassColors.InkSoft,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            download.progress.speedText,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = GlassColors.InkFaint,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                GlassButton(
                    onClick = {
                        if (available != null) onDownloadOrInstall() else onCheck()
                    },
                    enabled = !busy,
                    filled = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (checking) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                    } else if (!download.installRequested) {
                        GlassIconView(
                            if (available != null) GlassIcon.Download else GlassIcon.Refresh,
                            Modifier.size(17.dp),
                            tint = Color.White,
                        )
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        primaryLabel,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiniButton(
                        label = "重新检查",
                        leadingIcon = GlassIcon.Refresh,
                        enabled = !busy,
                        color = GlassColors.BlueDeep,
                        background = GlassColors.BlueSoft,
                        onClick = onCheck,
                    )
                    MiniButton(
                        label = "更新说明",
                        leadingIcon = GlassIcon.Book,
                        onClick = onOpenCurrentLog,
                    )
                    MiniButton(
                        label = "历史版本",
                        leadingIcon = GlassIcon.Clock,
                        onClick = onOpenHistory,
                    )
                }
            }

            if (available != null && available.updateLog.isNotBlank()) {
                GlassSectionLabel("更新内容")
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "v${available.versionName}",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.Bold,
                        color = GlassColors.BlueDeep,
                    )
                    Spacer(Modifier.height(4.dp))
                    ChangelogText(available.updateLog)
                }
            }

            GlassSectionLabel("设置")
            SettingsGroup(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "自动检查更新",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = GlassColors.Ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "打开 App 时自动检查新版本",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = GlassColors.InkSoft,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassSwitch(checked = autoCheck, onCheckedChange = onAutoCheckChange)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "更新包只从 GitHub Releases 下载，并校验发布者为 nanji0710/comfyui。",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 16.sp),
                color = GlassColors.InkFaint,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }
}

@Composable
private fun ChangelogPage(
    history: Boolean,
    state: UpdateUiState,
    releases: List<GitHubReleaseLog>?,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val available = (state as? UpdateUiState.Available)?.info
    Column(Modifier.fillMaxSize()) {
        IosNavBar(
            title = if (history) "历史版本日志" else "更新说明",
            backLabel = "返回",
            onBack = onBack,
        )
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        ) {
            if (!history) {
                GlassSectionLabel("本次更新")
                GlassCard(Modifier.fillMaxWidth()) {
                    if (available != null) {
                        Text(
                            "v${available.versionName}" + available.updateDate.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                            fontWeight = FontWeight.Bold,
                            color = GlassColors.Ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        ChangelogText(available.updateLog.ifBlank { "这个版本没有附带更新说明。" })
                    } else {
                        Text(
                            "当前版本 ${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                            fontWeight = FontWeight.Bold,
                            color = GlassColors.Ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "当前已经是最新版本，暂无新的更新说明。",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 20.sp),
                            color = GlassColors.InkSoft,
                        )
                    }
                }
            } else if (loading && releases == null) {
                Text(
                    "正在从 GitHub 获取历史版本日志…",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = GlassColors.InkSoft,
                    modifier = Modifier.padding(vertical = 16.dp, horizontal = 4.dp),
                )
            } else if (releases != null) {
                if (releases.isEmpty()) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(
                            "还没有发布记录。",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                            color = GlassColors.InkSoft,
                        )
                    }
                } else {
                    releases.forEachIndexed { index, release ->
                        if (index > 0) Spacer(Modifier.height(10.dp))
                        GlassCard(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "v${release.version}",
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = GlassColors.Ink,
                                    modifier = Modifier.weight(1f),
                                )
                                if (release.date.isNotBlank()) {
                                    Text(
                                        release.date,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = GlassColors.InkFaint,
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            ChangelogText(release.body.ifBlank { "暂无更新说明" })
                        }
                    }
                }
            } else if (failed) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "暂时连不上 GitHub，请检查网络后重试。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = GlassColors.Warn,
                    )
                    Spacer(Modifier.height(10.dp))
                    MiniButton(
                        label = "重试",
                        leadingIcon = GlassIcon.Refresh,
                        color = GlassColors.BlueDeep,
                        background = GlassColors.BlueSoft,
                        onClick = onRetry,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChangelogText(text: String) {
    Column(Modifier.fillMaxWidth()) {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) {
            Text(
                "暂无更新说明",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                color = GlassColors.InkSoft,
            )
        } else {
            lines.forEach { line ->
                when {
                    line.startsWith("-") || line.startsWith("•") -> {
                        Row(Modifier.padding(vertical = 4.dp)) {
                            Text(
                                "•",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                fontWeight = FontWeight.Bold,
                                color = GlassColors.Blue,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                line.trimStart('-', '•', ' ').trim(),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 20.sp),
                                color = GlassColors.InkSoft,
                            )
                        }
                    }
                    line.startsWith("#") -> {
                        Text(
                            line.trimStart('#').trim(),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.Bold,
                            color = GlassColors.Ink,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                        )
                    }
                    else -> {
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 20.sp),
                            color = GlassColors.InkSoft,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}
