package com.nanji.comfyworkbench.data

/**
 * 纯逻辑工具：不依赖 Android / Compose，方便用 JVM 单元测试覆盖。
 */

/**
 * 同一进行中任务的进度只增不减：服务端切换节点/图片的瞬间可能短暂返回更低的进度，
 * 直接展示会让进度条先退回去再涨上来（25%→0%→25%）。
 * 已结束的任务、首次出现的新任务保持原样。
 */
fun mergeQueueProgress(previous: List<QueueRun>?, incoming: List<QueueRun>): List<QueueRun> {
    val prevById = previous.orEmpty().associateBy { it.id }
    return incoming.map { run ->
        if (!run.isActive) return@map run
        val prev = prevById[run.id]?.progress?.takeIf { it in 0..100 } ?: return@map run
        val next = run.progress
        if (next !in 0..100 || next < prev) run.copy(progress = prev) else run
    }
}

/** 去掉种子类参数：交给服务端重新随机（「再来一张」必须这样，否则命中缓存返回同一张）。 */
fun Map<String, Any?>.withoutSeeds(): Map<String, Any?> =
    filterKeys { key -> !key.substringAfterLast('.').lowercase().contains("seed") }

/** 小黑盒帖子排序：按发布时间倒序，时间相同按 id 倒序（和后端 feed_post_sort_key 一致）。 */
val xhhFeedOrder: Comparator<XhhPost> =
    compareByDescending<XhhPost> { it.createdAt }.thenByDescending { it.id }
