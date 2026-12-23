package com.nanji.comfyworkbench.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.BuildConfig
import com.nanji.comfyworkbench.data.ApiException
import com.nanji.comfyworkbench.data.ApkDownloadManager
import com.nanji.comfyworkbench.data.Endpoints
import com.nanji.comfyworkbench.data.GenerationIslandService
import com.nanji.comfyworkbench.data.InstallOutcome
import com.nanji.comfyworkbench.data.LocalNetworkPermission
import com.nanji.comfyworkbench.data.LoginResult
import com.nanji.comfyworkbench.data.Me
import com.nanji.comfyworkbench.data.NotificationNav
import com.nanji.comfyworkbench.data.RunMonitor
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.Tailscale
import com.nanji.comfyworkbench.data.TemplateDetail
import com.nanji.comfyworkbench.data.UpdateChecker
import com.nanji.comfyworkbench.data.UrlPolicy
import com.nanji.comfyworkbench.data.WorkbenchApi
import com.nanji.comfyworkbench.data.WorkbenchStore
import com.nanji.comfyworkbench.data.isValidVersionName
import com.nanji.comfyworkbench.data.updateCheckErrorMessage
import com.nanji.comfyworkbench.data.updateDownloadErrorMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/* ───────────────────────── 线路选择底部面板 ───────────────────────── */

@OptIn(ExperimentalMaterial3Api::class)

@Composable
internal fun RouteSheet(
    currentLabel: String,
    currentBase: String,
    forcedPublic: Boolean,
    onAuto: () -> Unit,
    onPublic: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = WbColors.Sheet,
        scrimColor = WbColors.Scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Box(Modifier.width(37.dp).height(5.dp).clip(RoundedCornerShape(50)).background(WbColors.Handle))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 26.dp)) {
            Text(
                "线路",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.Ink,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "当前：$currentLabel\n$currentBase",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                color = WbColors.InkSoft,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Spacer(Modifier.height(12.dp))
            RouteOption(
                icon = WbIcon.Wifi,
                iconTint = WbColors.OkInk,
                iconBg = WbColors.GreenSoft,
                title = "自动选路",
                subtitle = "同 Wi-Fi 优先局域网",
                selected = !forcedPublic,
                onClick = onAuto,
            )
            Spacer(Modifier.height(8.dp))
            RouteOption(
                icon = WbIcon.Globe,
                iconTint = WbColors.Warn,
                iconBg = WbColors.OrangeSoft,
                title = "强制公网兜底",
                subtitle = "一直走 Funnel 固定地址",
                selected = forcedPublic,
                onClick = onPublic,
            )
        }
    }
}

@Composable
private fun RouteOption(
    icon: WbIcon,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(
                if (selected) {
                    Modifier
                        .background(WbColors.BlueSoft, shape)
                        .border(1.dp, WbColors.Blue.copy(alpha = 0.42f), shape)
                } else {
                    Modifier.liquidGlass(shape, WbTone.Surface, elevation = 2.dp)
                }
            )
            .clickable(interactionSource = null, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).background(iconBg, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            WbIconView(icon, Modifier.size(20.dp), tint = iconTint)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = FontWeight.SemiBold,
                color = if (selected) WbColors.BlueDeep else WbColors.Ink,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                color = WbColors.InkSoft,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (selected) {
            Box(
                Modifier.size(22.dp).background(WbColors.Blue, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                WbIconView(WbIcon.Check, Modifier.size(13.dp), tint = Color.White)
            }
        }
    }
}