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
        "other" to "其他",
    )

    const val FULL_KEY = "full"
    const val FULL_LABEL = "完整"

    val labels: Map<String, String> = positive.toMap()
    val drawOrder: List<String> = positive.map { it.first }

    fun label(key: String): String = when (key) {
        FULL_KEY -> FULL_LABEL
        else -> labels[key].orEmpty()
    }

    fun isDrawablePart(item: PromptItem): Boolean =
        !item.isNegative && item.parentId.isNotBlank() && item.category in labels
}
