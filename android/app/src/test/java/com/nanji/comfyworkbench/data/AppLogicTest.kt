package com.nanji.comfyworkbench.data

import com.nanji.comfyworkbench.ui.submitValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogicTest {

    private fun spec(
        key: String,
        type: String = "text",
        default: Any? = null,
        integer: Boolean = false,
        random: Boolean = false,
    ) = ParamSpec(
        key = key,
        label = key,
        type = type,
        default = default,
        min = null,
        max = null,
        step = null,
        options = emptyList(),
        multiline = false,
        integer = integer,
        random = random,
    )

    private fun template(vararg params: ParamSpec) =
        TemplateDetail(id = "tpl", name = "T", params = params.toList(), source = null)

    @Test
    fun randomSeedKeysForSubmit_onlyIncludesEnabledRandomParams() {
        val tpl = template(
            spec("seed_a", "number", 1, integer = true, random = true),
            spec("seed_b", "number", 2, integer = true, random = true),
            spec("seed_c", "number", 3, integer = true, random = true),
            spec("steps", "number", 8, integer = true, random = false),
        )
        val keys = randomSeedKeysForSubmit(
            tpl,
            mapOf("seed_a" to false, "seed_b" to true),
        )
        // seed_c 缺省按开启处理；seed_a 固定不随机；steps 不是 random 参数
        assertEquals(setOf("seed_b", "seed_c"), keys)
    }

    @Test
    fun submitValues_omitsRandomSeedsAndKeepsFixedSeedExplicitly() {
        val tpl = template(
            spec("seed_a", "number", 42, integer = true, random = true),
            spec("seed_b", "number", 7, integer = true, random = true),
            spec("steps", "number", 8, integer = true),
            spec("prompt", "text", ""),
        )
        val values = mapOf(
            "seed_a" to 123,
            "seed_b" to 7,
            "steps" to 12,
            "prompt" to "cat",
        )
        val submitted = submitValues(
            tpl,
            values,
            mapOf("seed_a" to false, "seed_b" to true),
        )
        // 固定种子显式保留（即使值和默认值一致）；随机种子省略；普通参数照常提交
        assertEquals(
            mapOf("seed_a" to 123, "steps" to 12, "prompt" to "cat"),
            submitted,
        )
        assertEquals(
            setOf("seed_b"),
            randomSeedKeysForSubmit(tpl, mapOf("seed_a" to false, "seed_b" to true)),
        )
    }

    @Test
    fun submitValues_missingSeedToggleDefaultsToRandom() {
        val tpl = template(
            spec("seed", "number", 5, integer = true, random = true),
            spec("prompt", "text", ""),
        )
        val submitted = submitValues(
            tpl,
            mapOf("seed" to 99, "prompt" to "dog"),
            emptyMap(),
        )
        assertEquals(mapOf("prompt" to "dog"), submitted)
        assertEquals(setOf("seed"), randomSeedKeysForSubmit(tpl, emptyMap()))
    }

    @Test
    fun withoutSeeds_dropsSeedKeysOnly() {
        val params = mapOf(
            "2.seed" to 123,
            "2.steps" to 8,
            "9.noise_seed" to 456,
            "prompt" to "cat",
        )
        val cleaned = params.withoutSeeds()
        assertEquals(setOf("2.steps", "prompt"), cleaned.keys)
        assertEquals(8, cleaned["2.steps"])
        assertEquals("cat", cleaned["prompt"])
    }

    @Test
    fun withoutSeeds_handlesEmptyMap() {
        assertTrue(emptyMap<String, Any?>().withoutSeeds().isEmpty())
    }

    @Test
    fun xhhFeedOrder_sortsByTimeDescThenIdAsc() {
        fun post(id: String, at: Long) = XhhPost(
            id = id,
            title = "t",
            author = "a",
            avatar = "",
            createdAt = at,
            url = "",
        )
        val sorted = listOf(post("b", 100), post("c", 300), post("a", 100), post("d", 200))
            .sortedWith(xhhFeedOrder)
        assertEquals(listOf("c", "d", "a", "b"), sorted.map { it.id })
    }

    @Test
    fun updateMetadata_sha256Validation() {
        assertTrue(isValidSha256Hex("a".repeat(64)))
        assertTrue(isValidSha256Hex("A1".repeat(32)))
        assertFalse(isValidSha256Hex("a".repeat(63)))
        assertFalse(isValidSha256Hex("z".repeat(64)))
        assertFalse(isValidSha256Hex(""))
        assertTrue(updateDownloadErrorMessage(ApkIntegrityException("bad")).contains("校验失败"))
    }

    @Test
    fun queueRunPhaseDrivesStatusDisplay() {
        fun run(
            status: String = "running",
            phase: String = "",
            executing: Boolean = true,
            progress: Int = -1,
            remaining: Int = -1,
            imageCount: Int = 0,
        ) = QueueRun(
            id = "r1",
            templateName = "T",
            status = status,
            createdAt = 0.0,
            duration = null,
            imageCount = imageCount,
            error = null,
            remaining = remaining,
            executing = executing,
            progress = progress,
            phase = phase,
        )

        val queued = run(phase = "queued", executing = false)
        assertTrue(queued.isWaitingInQueue)
        assertEquals("queued", queued.displayStatus)
        assertFalse(queued.isFinishing)

        val finishing = run(phase = "finishing", executing = false, progress = 100, remaining = 0, imageCount = 2)
        assertTrue(finishing.isFinishing)
        assertFalse(finishing.isWaitingInQueue)
        assertEquals("running", finishing.displayStatus)

        val generating = run(phase = "running", executing = true, progress = 50, remaining = 1)
        assertFalse(generating.isWaitingInQueue)
        assertFalse(generating.isFinishing)
        assertEquals("running", generating.displayStatus)

        // 旧服务端没有 phase 字段时，100%/收尾不能让 running 被误判成排队
        val legacyFinishing = run(executing = false, progress = 100, remaining = 0, imageCount = 2)
        assertTrue(legacyFinishing.isFinishing)
        assertFalse(legacyFinishing.isWaitingInQueue)
        assertEquals("running", legacyFinishing.displayStatus)
    }

    @Test
    fun promptThemes_matchBackendTaxonomy() {
        assertEquals(15, PromptThemes.labels.size)
        assertEquals("人像写真", PromptThemes.labels.first())
        assertEquals("通用", PromptThemes.labels.last())
        assertEquals(PromptThemes.labels.size, PromptThemes.labels.distinct().size)
    }

    @Test
    fun promptPack_slotTexts_mapsCategoryToCandidateTexts() {
        val pack = PromptPack(
            id = "p1",
            name = "室内人像",
            slots = listOf(
                PromptPackSlot("scene", "场景环境", listOf(PromptPackItem(text = "室内卧室"), PromptPackItem(text = "窗边"))),
                PromptPackSlot("pose", "姿势", listOf(PromptPackItem(text = "自然站立"))),
            ),
        )
        assertEquals(
            mapOf("scene" to listOf("室内卧室", "窗边"), "pose" to listOf("自然站立")),
            pack.slotTexts(),
        )
    }
}
