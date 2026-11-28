package build.raft.app.files

import build.raft.app.data.AttachmentPreviewContent
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftNetworkClient
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftAttachmentDiffPreviewTest {
    private class ScriptedDiffNetworkClient(
        private val responses: ArrayDeque<HomeNetworkResponse>,
        private val firstGate: CompletableDeferred<Unit>? = null,
        private val onFirstStarted: CompletableDeferred<Unit>? = null,
    ) : RaftNetworkClient {
        val paths = mutableListOf<String>()
        val queries = mutableListOf<List<Pair<String, String>>>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            val idx = paths.size
            paths += path
            queries += query
            if (idx == 0 && firstGate != null) {
                onFirstStarted?.complete(Unit)
                firstGate.await()
            }
            return responses.removeFirst()
        }
    }

    @Test
    fun detectsDiffAndPatchAttachmentsByExtensionOrMime() {
        assertTrue(isDiffPatchAttachment("changes.diff", null))
        assertTrue(isDiffPatchAttachment("fix.PATCH", "text/plain"))
        assertTrue(isDiffPatchAttachment("untitled", "text/x-diff; charset=utf-8"))
        assertTrue(isDiffPatchAttachment("untitled", "application/x-patch"))
        assertFalse(isDiffPatchAttachment("notes.md", "text/markdown"))
        assertFalse(isDiffPatchAttachment("diff.txt", "text/plain"))
    }

    @Test
    fun computesUnifiedDiffStatsAcrossGitIndexHunkOnlyAndCrlfDiffs() {
        val sample =
            "diff --git a/my file.kt b/my file.kt\r\n" +
                "--- a/my file.kt\r\n" +
                "+++ b/my file.kt\r\n" +
                "@@ -1,2 +1,3 @@\r\n" +
                " keep\r\n" +
                "-old\r\n" +
                "+new1\r\n" +
                "+new2\r\n" +
                "Index: b.kt\r\n" +
                "--- b.kt\r\n" +
                "+++ /dev/null\r\n" +
                "@@ -10,1 +0,0 @@\r\n" +
                "-gone\r\n"
        val stats = computeUnifiedDiffStats(sample)
        assertEquals(AttachmentPreviewContent.Diff(files = 2, hunks = 2, additions = 2, deletions = 2), stats)

        val hunkOnly = "@@ -1,1 +1,2 @@\n-old\n+new\n+more\n"
        assertEquals(AttachmentPreviewContent.Diff(files = 1, hunks = 1, additions = 2, deletions = 1), computeUnifiedDiffStats(hunkOnly))

        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("diff --git a/a.kt b/a.kt"))
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("Index: b.kt"))
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("+++ b/a.kt"))
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("--- a/a.kt"))
        assertEquals(RaftUnifiedDiffLineKind.HunkHeader, classifyUnifiedDiffLine("@@ -1,2 +1,3 @@"))
        assertEquals(RaftUnifiedDiffLineKind.Addition, classifyUnifiedDiffLine("+added"))
        assertEquals(RaftUnifiedDiffLineKind.Deletion, classifyUnifiedDiffLine("-removed"))
        assertEquals(RaftUnifiedDiffLineKind.Context, classifyUnifiedDiffLine(" unchanged"))
    }

    @Test
    fun summaryHostCachesTerminalAnswersPeeksSynchronouslyAndDoesNotPinUnavailable() = runBlocking {
        val network =
            ScriptedDiffNetworkClient(
                ArrayDeque(
                    listOf(
                        HomeNetworkResponse(code = 200, bodyText = """{"status":"unsupported","reason":"unavailable"}"""),
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"status":"ok","data":{"kind":"diff","stats":{"files":3,"hunks":5,"additions":42,"deletions":7}}}""",
                        ),
                    )
                )
            )
        val host = RaftThreadAttachmentDiffSummaryHost(network)

        assertNull(host.peekCached("att-1"))
        assertNull(host.loadDiffStats("att-1"))
        assertNull(host.peekCached("att-1"))

        val loaded = host.loadDiffStats("att-1")
        val expected = AttachmentPreviewContent.Diff(files = 3, hunks = 5, additions = 42, deletions = 7)
        assertEquals(expected, loaded)
        assertEquals(RaftDiffSummaryLookup.Stats(expected), host.peekCached("att-1"))
        // Third call hits cache (no extra network call)
        assertEquals(expected, host.loadDiffStats("att-1"))
        assertEquals(2, network.paths.size)
        assertEquals("attachments/att-1/preview", network.paths.first())
        assertEquals(listOf("view" to "summary"), network.queries.first())
    }

    @Test
    fun ownerCancellationAllowsActiveWaiterToRecoverAndFetch() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val network =
            ScriptedDiffNetworkClient(
                responses =
                    ArrayDeque(
                        listOf(
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"status":"ok","data":{"kind":"diff","stats":{"files":1,"hunks":1,"additions":4,"deletions":2}}}""",
                            ),
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"status":"ok","data":{"kind":"diff","stats":{"files":1,"hunks":1,"additions":4,"deletions":2}}}""",
                            ),
                        )
                    ),
                firstGate = gate,
                onFirstStarted = started,
            )
        val host = RaftThreadAttachmentDiffSummaryHost(network)

        val owner = async { host.loadDiffStats("att-cancel") }
        started.await()
        val waiter = async { host.loadDiffStats("att-cancel") }
        yield()
        yield()
        owner.cancel()
        val recovered = waiter.await()
        assertEquals(AttachmentPreviewContent.Diff(files = 1, hunks = 1, additions = 4, deletions = 2), recovered)
        assertEquals(2, network.paths.size)
    }
}
