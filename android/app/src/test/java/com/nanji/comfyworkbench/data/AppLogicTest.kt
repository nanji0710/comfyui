package com.nanji.comfyworkbench.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogicTest {

    private fun run(
        id: String,
        status: String = "running",
        progress: Int = -1,
        batch: Int = 4,
        remaining: Int = 4,
        executing: Boolean = true,
    ) = QueueRun(
        id = id,
        templateName = "zimage",
        status = status,
        createdAt = 1.0,
        duration = null,
        imageCount = 0,
        batch = batch,
        error = null,
        remaining = remaining,
        executing = executing,
        progress = progress,
    )

    @Test
    fun mergeQueueProgress_keepsMonotonicForActiveRuns() {
        val first = listOf(run("r1", progress = 25))
        val stale = listOf(run("r1", progress = 0))
        val merged = mergeQueueProgress(first, stale)
        assertEquals(25, merged.single().progress)
    }

    @Test
    fun mergeQueueProgress_acceptsHigherOrEqualProgress() {
        val first = listOf(run("r1", progress = 25))
        val higher = listOf(run("r1", progress = 50))
        assertEquals(50, mergeQueueProgress(first, higher).single().progress)
        assertEquals(25, mergeQueueProgress(first, listOf(run("r1", progress = 25))).single().progress)
    }

    @Test
    fun mergeQueueProgress_ignoresUnknownPlaceholderFromServer() {
        val first = listOf(run("r1", progress = 50))
        val unknown = listOf(run("r1", progress = -1))
        assertEquals(50, mergeQueueProgress(first, unknown).single().progress)
    }

    @Test
    fun mergeQueueProgress_doesNotFreezeFinishedRuns() {
        val first = listOf(run("r1", progress = 50))
        val done = listOf(run("r1", status = "done", progress = 100))
        assertEquals(100, mergeQueueProgress(first, done).single().progress)
    }

    @Test
    fun mergeQueueProgress_newRunStartsFromItsOwnValue() {
        val merged = mergeQueueProgress(emptyList(), listOf(run("r2", progress = 10)))
        assertEquals(10, merged.single().progress)
    }

    @Test
    fun mergeQueueProgress_keepsOtherFieldsAndOrder() {
        val first = listOf(run("r1", progress = 40, remaining = 3), run("r2", progress = 10))
        val incoming = listOf(run("r2", progress = 5), run("r1", progress = 20, remaining = 2))
        val merged = mergeQueueProgress(first, incoming)
        assertEquals(listOf("r2", "r1"), merged.map { it.id })
        assertEquals(10, merged[0].progress)
        assertEquals(40, merged[1].progress)
        assertEquals(2, merged[1].remaining)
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
    fun xhhFeedOrder_sortsByTimeDescThenIdDesc() {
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
        assertEquals(listOf("c", "d", "b", "a"), sorted.map { it.id })
    }
}
