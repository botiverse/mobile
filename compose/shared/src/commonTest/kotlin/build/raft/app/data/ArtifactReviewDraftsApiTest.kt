package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ArtifactReviewDraftsApiTest {
    @Test
    fun parseArtifactReviewDraftSummariesFormatsMentionsSortsAndDropsInvalidIds() {
        val body =
            """
            {
              "drafts": [
                {
                  "artifactId": "pt_22222222-2222-4222-8222-222222222222",
                  "title": "Older Spec",
                  "draftCount": 1,
                  "latestBody": [
                    {"type": "text", "text": "Ask "},
                    {"type": "mention", "actor": {"name": "alice", "displayName": "Alice Chen"}},
                    {"type": "text", "text": " and "},
                    {"type": "mention", "actor": {"name": "bob", "displayName": ""}},
                    {"type": "text", "text": " please"}
                  ],
                  "latestHasImages": false,
                  "updatedAt": "2026-12-07T04:00:00.000Z"
                },
                {
                  "artifactId": "not-an-artifact-id",
                  "title": "Bad",
                  "draftCount": 3,
                  "latestBody": [{"type": "text", "text": "ignored"}],
                  "latestHasImages": false,
                  "updatedAt": "2026-12-07T06:00:00.000Z"
                },
                {
                  "artifactId": "pt_11111111-1111-4111-8111-111111111111",
                  "title": "",
                  "draftCount": 0,
                  "latestBody": [],
                  "latestHasImages": true,
                  "updatedAt": "2026-12-07T05:30:00.000Z"
                }
              ],
              "hasMore": true
            }
            """.trimIndent()

        val parsed = assertNotNull(parseArtifactReviewDraftSummaries(body))
        assertTrue(parsed.hasMore)
        assertEquals(2, parsed.drafts.size)

        val newest = parsed.drafts[0]
        assertEquals("pt_11111111-1111-4111-8111-111111111111", newest.artifactId)
        assertEquals("", newest.title)
        assertEquals(1, newest.draftCount)
        assertEquals("", newest.previewText)
        assertTrue(newest.latestHasImages)
        assertNotNull(newest.updatedAtEpochMillis)

        val older = parsed.drafts[1]
        assertEquals("pt_22222222-2222-4222-8222-222222222222", older.artifactId)
        assertEquals("Older Spec", older.title)
        assertEquals("Ask @Alice Chen and @bob please", older.previewText)
        assertFalse(older.latestHasImages)
    }

    @Test
    fun parseArtifactReviewDraftSummariesCoercesExplicitNullsToDefaults() {
        val body =
            """
            {
              "drafts": [
                {
                  "artifactId": "pt_11111111-1111-4111-8111-111111111111",
                  "title": null,
                  "draftCount": 1,
                  "latestBody": [
                    {"type": "text", "text": null},
                    {"type": "mention", "actor": {"name": "alice", "displayName": null}}
                  ],
                  "latestHasImages": false,
                  "updatedAt": "2026-12-07T05:30:00.000Z"
                }
              ],
              "hasMore": false
            }
            """.trimIndent()
        val parsed = assertNotNull(parseArtifactReviewDraftSummaries(body))
        val item = parsed.drafts.single()
        assertEquals("", item.title)
        assertEquals("@alice", item.previewText)
    }

    @Test
    fun parseArtifactReviewDraftSummariesReturnsNullForMalformedOrBlankBody() {
        assertNull(parseArtifactReviewDraftSummaries(null))
        assertNull(parseArtifactReviewDraftSummaries("   "))
        assertNull(parseArtifactReviewDraftSummaries("{broken"))
    }

    @Test
    fun storeCoalescesInFlightRequestsRespectsBackoffAndForceRefresh() =
        runTest {
            var now = 1_000L
            var calls = 0
            val gate = CompletableDeferred<HomeNetworkResponse>()
            var nextResponse: HomeNetworkResponse? = null
            val api =
                object : RaftArtifactReviewDraftsApi {
                    override suspend fun list(serverId: String, priority: DataRequestPriority): HomeNetworkResponse {
                        calls += 1
                        return nextResponse ?: gate.await()
                    }
                }
            val store = SharedArtifactReviewDraftsStore(api = api, scope = backgroundScope, nowMillis = { now })

            // Unseen non-empty scope is unsettled on Frame 1 before first refresh completes (no empty-state flash).
            assertFalse(store.current("u1", "s1").settled)
            assertTrue(store.current("", "s1").settled)

            // Concurrent calls coalesce into one request and keep initial scope unsettled while in-flight.
            val job1 = store.refresh(accountId = "u1", serverId = "s1")
            val job2 = store.refresh(accountId = "u1", serverId = "s1")
            assertNotNull(job1)
            assertEquals(job1, job2)
            assertFalse(store.current("u1", "s1").settled)

            gate.complete(
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"drafts":[{"artifactId":"pt_11111111-1111-4111-8111-111111111111","title":"Plan","draftCount":2,"latestBody":[{"type":"text","text":"Check v2"}],"latestHasImages":false,"updatedAt":"2026-12-07T05:00:00.000Z"}],"hasMore":false}""",
                )
            )
            advanceUntilIdle()
            assertEquals(1, calls)
            val loaded = store.current("u1", "s1")
            assertTrue(loaded.settled)
            assertEquals(1, loaded.entries.size)
            assertEquals("Plan", loaded.entries.single().title)
            assertEquals(2, loaded.entries.single().draftCount)

            // Within minAgeMillis: skipped.
            now += 5_000L
            assertNull(store.refresh(accountId = "u1", serverId = "s1", minAgeMillis = ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS))
            assertEquals(1, calls)

            // Past minAgeMillis: refreshes, and on transient 500 preserves prior entries and backs off.
            now += 20_000L
            nextResponse = HomeNetworkResponse(code = 500, bodyText = "error")
            store.refresh(accountId = "u1", serverId = "s1", minAgeMillis = ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS)
            advanceUntilIdle()
            assertEquals(2, calls)
            assertEquals(1, store.current("u1", "s1").entries.size)
            assertTrue(store.current("u1", "s1").settled)

            // Within retry backoff: skipped unless force=true.
            now += 10_000L
            assertNull(store.refresh(accountId = "u1", serverId = "s1", minAgeMillis = ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS))
            assertEquals(2, calls)

            nextResponse = HomeNetworkResponse(code = 200, bodyText = """{"drafts":[],"hasMore":false}""")
            store.refresh(accountId = "u1", serverId = "s1", force = true)
            advanceUntilIdle()
            assertEquals(3, calls)
            assertEquals(emptyList(), store.current("u1", "s1").entries)
        }

    @Test
    fun storeTreats403And404AsDefiniteAbsenceAndFencesDropServerAndClearAll() =
        runTest {
            var now = 1_000L
            var calls = 0
            val gate = CompletableDeferred<HomeNetworkResponse>()
            var mode = "403"
            val api =
                object : RaftArtifactReviewDraftsApi {
                    override suspend fun list(serverId: String, priority: DataRequestPriority): HomeNetworkResponse {
                        calls += 1
                        return when (mode) {
                            "403" -> HomeNetworkResponse(code = 403, bodyText = """{"code":"ARTIFACTS_NOT_ENABLED"}""")
                            "gate" -> gate.await()
                            else -> HomeNetworkResponse(code = 200, bodyText = """{"drafts":[],"hasMore":false}""")
                        }
                    }
                }
            val store = SharedArtifactReviewDraftsStore(api = api, scope = backgroundScope, nowMillis = { now })

            store.refresh(accountId = "u1", serverId = "s1")
            advanceUntilIdle()
            assertEquals(1, calls)
            assertEquals(ArtifactReviewDraftsState.Empty, store.current("u1", "s1"))
            // Definite absence caches fetchedAt so non-forced refresh with minAge=null does not loop.
            assertNull(store.refresh(accountId = "u1", serverId = "s1"))
            assertEquals(1, calls)

            // invalidateServer allows immediate re-fetch; dropServer fences stale in-flight completion.
            store.invalidateServer("s1")
            mode = "gate"
            store.refresh(accountId = "u1", serverId = "s1")
            runCurrent()
            assertEquals(2, calls)
            store.dropServer("s1")
            gate.complete(
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"drafts":[{"artifactId":"pt_11111111-1111-4111-8111-111111111111","title":"Stale","draftCount":1,"latestBody":[],"latestHasImages":false,"updatedAt":"2026-12-07T05:00:00.000Z"}],"hasMore":false}""",
                )
            )
            advanceUntilIdle()
            assertEquals(emptyList(), store.current("u1", "s1").entries)

            // clearAll drops every scope cleanly.
            store.clearAll()
            assertEquals(emptyMap(), store.states.value)
        }

    @Test
    fun invalidateServerFencesPreInvalidationInFlightAndAllowsFreshForceRefresh() =
        runTest {
            var now = 1_000L
            var calls = 0
            val firstGate = CompletableDeferred<HomeNetworkResponse>()
            val secondGate = CompletableDeferred<HomeNetworkResponse>()
            val api =
                object : RaftArtifactReviewDraftsApi {
                    override suspend fun list(serverId: String, priority: DataRequestPriority): HomeNetworkResponse {
                        calls += 1
                        return when (calls) {
                            1 ->
                                HomeNetworkResponse(
                                    code = 200,
                                    bodyText = """{"drafts":[{"artifactId":"pt_11111111-1111-4111-8111-111111111111","title":"Initial","draftCount":1,"latestBody":[{"type":"text","text":"v1"}],"latestHasImages":false,"updatedAt":"2026-12-07T04:00:00.000Z"}],"hasMore":false}""",
                                )
                            2 -> firstGate.await()
                            else -> secondGate.await()
                        }
                    }
                }
            val store = SharedArtifactReviewDraftsStore(api = api, scope = backgroundScope, nowMillis = { now })

            store.refresh(accountId = "u1", serverId = "s1")
            advanceUntilIdle()
            assertEquals("Initial", store.current("u1", "s1").entries.single().title)

            // Start a background refresh (call #2) that is still in-flight when the Artifact viewer closes.
            now += 20_000L
            val staleJob = store.refresh(accountId = "u1", serverId = "s1", minAgeMillis = ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS)
            assertNotNull(staleJob)
            runCurrent()
            assertEquals(2, calls)

            // Viewer closes -> invalidateServer keeps cached "Initial" visible (no empty flash) and cancels staleJob.
            store.invalidateServer("s1")
            assertEquals("Initial", store.current("u1", "s1").entries.single().title)

            // Subsequent force refresh starts call #3 rather than coalescing onto staleJob.
            val freshJob = store.refresh(accountId = "u1", serverId = "s1", force = true)
            assertNotNull(freshJob)
            assertTrue(freshJob !== staleJob)

            firstGate.complete(
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"drafts":[{"artifactId":"pt_11111111-1111-4111-8111-111111111111","title":"StalePreEdit","draftCount":1,"latestBody":[],"latestHasImages":false,"updatedAt":"2026-12-07T04:30:00.000Z"}],"hasMore":false}""",
                )
            )
            secondGate.complete(
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"drafts":[{"artifactId":"pt_11111111-1111-4111-8111-111111111111","title":"PostEdit","draftCount":2,"latestBody":[{"type":"text","text":"v2"}],"latestHasImages":false,"updatedAt":"2026-12-07T05:00:00.000Z"}],"hasMore":false}""",
                )
            )
            advanceUntilIdle()
            assertEquals(3, calls)
            assertEquals("PostEdit", store.current("u1", "s1").entries.single().title)
            assertEquals(2, store.current("u1", "s1").entries.single().draftCount)
        }
}
