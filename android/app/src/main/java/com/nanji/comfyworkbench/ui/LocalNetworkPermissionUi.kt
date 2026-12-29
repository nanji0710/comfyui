package com.nanji.comfyworkbench.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanji.comfyworkbench.data.LocalNetworkPermission

/** 本地网络权限请求器：先说明用途，再拉起真实系统权限；拒绝后跳系统设置。 */
internal data class LocalNetworkPermissionRequester(
    val missing: Boolean,
    val request: () -> Unit,
)

@Composable
internal fun rememberLocalNetworkPermissionRequester(): LocalNetworkPermissionRequester {
    val context = LocalContext.current
    val revision = LocalNetworkPermission.revision.value
    var confirm by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        LocalNetworkPermission.notifyChanged()
        if (!granted) LocalNetworkPermission.openSettings(context)
    }
    val missing = remember(revision) {
        LocalNetworkPermission.isRequired(context) && !LocalNetworkPermission.isGranted(context)
    }
    val request: () -> Unit = remember {
        {
            if (LocalNetworkPermission.isRequired(context) && !LocalNetworkPermission.isGranted(context)) {
                confirm = true
            }
        }
    }
    if (confirm) {
        WbDialog(
            title = "允许访问本地网络？",
            message = "用于发现并连接同一 Wi-Fi 下的 ComfyUI 工作站，不影响公网连接。",
            confirmLabel = "允许访问",
            dismissLabel = "暂不允许",
            onConfirm = {
                confirm = false
                if (LocalNetworkPermission.isRequired(context)) {
                    launcher.launch(LocalNetworkPermission.PERMISSION)
                } else {
                    LocalNetworkPermission.openSettings(context)
                }
            },
            onDismiss = { confirm = false },
        )
    }
    return LocalNetworkPermissionRequester(missing, request)
}

/** V3 首页内联横幅：未授权时提示，点击「去授权」走说明确认面板。 */
@Composable
internal fun LocalNetworkPermissionBanner(
    modifier: Modifier = Modifier,
    onRequest: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(WbColors.Warn.copy(alpha = 0.12f))
            .border(1.dp, WbColors.Warn.copy(alpha = 0.24f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WbIconView(WbIcon.Wifi, Modifier.size(17.dp), tint = WbColors.WarnInk)
        Column(Modifier.weight(1f)) {
            Text(
                "本地网络权限未开启",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.WarnInk,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "无法自动发现局域网内的 ComfyUI 工作站",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = WbColors.WarnInk.copy(alpha = 0.86f),
            )
        }
        Box(
            Modifier
                .height(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onRequest)
                .padding(horizontal = 11.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "去授权",
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                fontWeight = FontWeight.Bold,
                color = WbColors.WarnInk,
            )
        }
    }
}
