package com.nanji.comfyworkbench.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nanji.comfyworkbench.data.ParamSpec

/**
 * V3 全屏专注编辑：把提示词从表单卡片中抽离出来，保留原输入、字数与清空操作。
 * 输入框内部滚动不带动整页，关闭后回到表单并把光标放到正文开头（交由 WbTextField 同步）。
 */
@Composable
internal fun PromptFocusEditor(
    spec: ParamSpec,
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(WbColors.Bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WbIconButton(
                        icon = WbIcon.ArrowLeft,
                        onClick = onDismiss,
                        size = 40.dp,
                        contentDescription = "返回表单",
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            spec.label.ifBlank { "提示词" },
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp),
                            fontWeight = FontWeight.ExtraBold,
                            color = WbColors.Ink,
                            maxLines = 1,
                        )
                        Text(
                            "专注编辑 · 退出自动保留输入",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            color = WbColors.InkSoft,
                            maxLines = 1,
                        )
                    }
                    Text(
                        "${value.length} / 2000",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = WbColors.InkFaint,
                    )
                }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(WbColors.Surface)
                        .verticalScroll(rememberScrollState())
                        .padding(4.dp),
                ) {
                    WbTextField(
                        value = value,
                        onValueChange = onValueChange,
                        label = "",
                        placeholder = "描述你想要的画面…",
                        minLines = 14,
                        maxLines = 30,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WbButton(
                        onClick = { if (value.isNotEmpty()) onValueChange("") },
                        enabled = value.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
                    ) {
                        Text(
                            "清空",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = WbColors.InkSoft,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    WbButton(
                        onClick = onDismiss,
                        filled = true,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 11.dp),
                    ) {
                        WbIconView(WbIcon.Check, Modifier.size(15.dp), tint = androidx.compose.ui.graphics.Color.White)
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "完成编辑",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                            fontWeight = FontWeight.Bold,
                            color = androidx.compose.ui.graphics.Color.White,
                        )
                    }
                }
            }
        }
    }
}
