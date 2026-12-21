package com.nanji.comfyworkbench.data

/**
 * 纯逻辑工具：不依赖 Android / Compose，方便用 JVM 单元测试覆盖。
 */


/** 本次提交需要让服务端随机的种子 key：仅 random 参数且随机开关打开（缺省视为开启）。 */
fun randomSeedKeysForSubmit(
    template: TemplateDetail,
    randomSeeds: Map<String, Boolean>,
): Set<String> = template.params
    .filter { it.random && (randomSeeds[it.key] ?: true) }
    .map { it.key }
    .toSet()

/** 去掉种子类参数：交给服务端重新随机（「再来一张」必须这样，否则命中缓存返回同一张）。 */
fun Map<String, Any?>.withoutSeeds(): Map<String, Any?> =
    filterKeys { key -> !key.substringAfterLast('.').lowercase().contains("seed") }

/** 小黑盒帖子排序：按发布时间倒序，时间相同按 id 倒序（和后端 feed_post_sort_key 一致）。 */
val xhhFeedOrder: Comparator<XhhPost> =
    compareByDescending<XhhPost> { it.createdAt }.thenByDescending { it.id }
