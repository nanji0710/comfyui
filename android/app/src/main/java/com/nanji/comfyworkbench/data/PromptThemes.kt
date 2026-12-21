package com.nanji.comfyworkbench.data

/** 提示词主题标签：与服务端 prompt_classifier.py 的 PROMPT_THEMES 顺序一致。 */
object PromptThemes {
    val labels: List<String> = listOf(
        "人像写真",
        "夏日海边",
        "冬日雪景",
        "都市夜景",
        "街拍日常",
        "室内居家",
        "校园青春",
        "古风国风",
        "二次元动漫",
        "赛博科幻",
        "自然旅拍",
        "职场商务",
        "复古胶片",
        "美食静物",
        "通用",
    )
}
