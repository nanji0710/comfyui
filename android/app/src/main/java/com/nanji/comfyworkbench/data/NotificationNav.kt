package com.nanji.comfyworkbench.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 通知/灵动岛点击后的待处理跳转目标（run_id），由 MainActivity 写入、AppRoot 消费。 */
object NotificationNav {
    private val _runId = MutableStateFlow<String?>(null)
    val runId: StateFlow<String?> = _runId.asStateFlow()

    private val runIdRe = Regex("^[A-Za-z0-9_-]{1,64}$")

    fun openRun(id: String?) {
        val value = id?.trim().orEmpty()
        if (runIdRe.matches(value)) _runId.value = value
    }

    fun consume() {
        _runId.value = null
    }
}
