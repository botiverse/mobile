package build.raft.app.markdown

import build.raft.app.components.RaftAppTextAutospace
import build.raft.designsystem.text.raftAutospacedOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlinx.coroutines.test.runTest

class RaftMarkdownPreparseTest {
    @Test
    fun emptyOrNonPositiveLimitShortCircuits() = runTest {
        val empty = prepareRaftMarkdownFullRendererBodies(emptyList())
        assertEquals(0, empty.requestedCount)
        assertEquals(0, empty.parsedCount)
        assertEquals(0, empty.cacheHitCount)
        assertEquals(0, empty.scheduledCount)

        val capped = prepareRaftMarkdownFullRendererBodies(listOf("hello **world**"), maxBodies = 0)
        assertEquals(0, capped.requestedCount)
        assertEquals(0, capped.scheduledCount)
    }

    @Test
    fun deduplicatesCapsAndCachesAcrossCalls() = runTest {
        val firstBody = "raft-markdown-preparse-test-a: **bold** and `code`"
        val secondBody = "raft-markdown-preparse-test-b: - item 1\n- item 2"
        val thirdBody = "raft-markdown-preparse-test-c: > quote"

        val firstPass =
            prepareRaftMarkdownFullRendererBodies(
                bodies = listOf("   ", firstBody, firstBody, secondBody, thirdBody),
                maxBodies = 2,
            )
        assertEquals(2, firstPass.requestedCount)
        assertEquals(2, firstPass.scheduledCount)
        assertEquals(2, firstPass.parsedCount)
        assertEquals(0, firstPass.cacheHitCount)

        val secondPass =
            prepareRaftMarkdownFullRendererBodies(
                bodies = listOf(firstBody, secondBody),
                maxBodies = 2,
            )
        assertEquals(2, secondPass.requestedCount)
        assertEquals(0, secondPass.scheduledCount)
        assertEquals(2, secondPass.cacheHitCount)
        assertEquals(0, secondPass.parsedCount)
    }

    @Test
    fun prewarmRaftMarkdownAutospaceSkipsFencedCodeAndHandlesCrlfAndInlineBackticks() {
        val mixedParagraph = "用AI修了3个bug并发布iOS版本"
        val inlineTripleBacktick = "```foo```后接中文和Raft"
        val secondParagraph = "再看Raft的1.42性能"
        val body =
            "$mixedParagraph\r\n   \r\n" +
                "```kotlin\r\nval 中文 = \"codeFence123\"\r\n```\r\n\r\n" +
                "~~~\r\nval 另一段 = \"tildeFence456\"\r\n~~~\r\n\r\n" +
                "这是纯中文段落，没有任何英文或数字。\r\n\r\n" +
                "$inlineTripleBacktick\r\n\r\n" +
                secondParagraph

        val warmed = prewarmRaftMarkdownAutospace(body, RaftAppTextAutospace)
        assertEquals(3, warmed)
        assertEquals(0, prewarmRaftMarkdownAutospace("纯中文无英文和数字", RaftAppTextAutospace))
        assertEquals(0, prewarmRaftMarkdownAutospace("Pure ASCII English 12345", RaftAppTextAutospace))

        // Warmed paragraphs are served directly from the shared autospace cache.
        val firstLookup = raftAutospacedOrNull(mixedParagraph, 0f, chinese = false)
        val secondLookup = raftAutospacedOrNull(mixedParagraph, 0f, chinese = false)
        assertNotNull(firstLookup)
        assertSame(firstLookup, secondLookup)
    }

    @Test
    fun prepareRaftMarkdownFullRendererBodiesWarmsAutospaceWhenEnabled() = runTest {
        val body = "raft-autospace-prewarm-body: 用AI验证1.42版本性能"
        val result =
            prepareRaftMarkdownFullRendererBodies(
                bodies = listOf(body, body),
                maxBodies = 4,
                autospace = RaftAppTextAutospace,
            )
        assertEquals(1, result.requestedCount)
        val first = raftAutospacedOrNull(body, 0f, chinese = false)
        val second = raftAutospacedOrNull(body, 0f, chinese = false)
        assertNotNull(first)
        assertSame(first, second)
    }
}
