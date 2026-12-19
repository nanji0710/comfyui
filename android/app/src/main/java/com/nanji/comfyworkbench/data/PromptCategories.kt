package com.nanji.comfyworkbench.data

/** 正向提示词的自动拆分分类；分类 key 与服务端 prompt_classifier.py 保持一致。 */
object PromptCategories {
    val positive: List<Pair<String, String>> = listOf(
        "character" to "人物",
        "clothing" to "服装配饰",
        "pose" to "姿势",
        "action" to "动作",
        "expression" to "表情",
        "scene" to "场景环境",
        "camera" to "镜头构图",
        "lighting" to "光线氛围",
        "style" to "画质风格",
    )

    val labels: Map<String, String> = positive.toMap()
    val drawOrder: List<String> = positive.map { it.first }

    fun label(key: String): String = labels[key].orEmpty()

    /** 旧版「其他」分类已从词库移除；即使旧缓存仍有残留也不再展示/参与抽卡。 */
    fun isHidden(category: String): Boolean = category.trim().equals("other", ignoreCase = true)

    fun isDrawablePart(item: PromptItem): Boolean =
        !item.isNegative && !item.disabled && item.category in labels
}
