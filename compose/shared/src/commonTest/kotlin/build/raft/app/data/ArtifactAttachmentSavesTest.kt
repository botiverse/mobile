package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ArtifactAttachmentSavesTest {
    private val sampleCardJson =
        """
        {
          "id": "pt_11111111-1111-1111-1111-111111111111",
          "url": "https://app.raft.build/artifacts/pt_11111111-1111-1111-1111-111111111111",
          "title": "Q4 Report",
          "kind": "markdown",
          "version": 2,
          "pinned": false,
          "latestVersion": 2,
          "author": { "type": "user", "id": "u-1", "name": "alice", "displayName": "Alice" },
          "createdAt": "2026-11-28T10:00:00Z",
          "updatedAt": "2026-11-28T10:05:00Z",
          "commentCount": 0,
          "home": { "kind": "server" }
        }
        """.trimIndent()

    @Test
    fun canSaveAttachmentAsArtifactEnforcesPendingOptimisticAndSizeCaps() {
        assertTrue(canSaveAttachmentAsArtifact("att-1", "notes.md", ARTIFACT_SAVE_MAX_TEXT_BYTES))
        assertFalse(canSaveAttachmentAsArtifact("att-1", "notes.md", ARTIFACT_SAVE_MAX_TEXT_BYTES + 1))

        assertTrue(canSaveAttachmentAsArtifact("att-2", "photo.png", ARTIFACT_SAVE_MAX_BINARY_BYTES))
        assertFalse(canSaveAttachmentAsArtifact("att-2", "photo.png", ARTIFACT_SAVE_MAX_BINARY_BYTES + 1))

        assertTrue(isArtifactTextFileName("docs/diagram.SVG"))
        assertTrue(isArtifactTextFileName("data.json"))
        assertFalse(isArtifactTextFileName("archive.zip"))
        assertFalse(isArtifactTextFileName(".env"))

        assertFalse(canSaveAttachmentAsArtifact("optimistic-att-123", "notes.md", 100))
        assertFalse(canSaveAttachmentAsArtifact("local-att-123", "notes.md", 100))
        assertFalse(canSaveAttachmentAsArtifact("att-3", "notes.md", 100, pending = true))
    }

    @Test
    fun parseAttachmentSavesHandlesOkAndUnavailableAndIgnoresUnknownStatus() {
        val body =
            """
            {
              "saves": [
                {
                  "attachmentId": "att-ok",
                  "savedAs": { "status": "ok", "card": $sampleCardJson }
                },
                {
                  "attachmentId": "att-hidden",
                  "savedAs": { "status": "unavailable", "url": "https://app.raft.build/artifacts/pt_22222222-2222-2222-2222-222222222222" }
                },
                {
                  "attachmentId": "att-deleted",
                  "savedAs": { "status": "deleted", "url": "https://app.raft.build/artifacts/pt_33333333-3333-3333-3333-333333333333" }
                }
              ]
            }
            """.trimIndent()

        val parsed = parseArtifactAttachmentSavesResponse(body, listOf("app.raft.build"))!!
        val ok = assertIs<ArtifactAttachmentSaveRef.Ok>(parsed["att-ok"])
        assertEquals("Q4 Report", ok.summary.title)
        assertEquals(2, ok.summary.version)

        val unavailable = assertIs<ArtifactAttachmentSaveRef.Unavailable>(parsed["att-hidden"])
        assertEquals("pt_22222222-2222-2222-2222-222222222222", unavailable.artifactId)
        assertNull(parsed["att-deleted"])
    }

    @Test
    fun parseSaveAttachmentErrorMapsWebErrorCodesAndRetryability() {
        assertEquals(
            ArtifactSaveAttachmentOutcome.AlreadySavedHidden,
            parseArtifactSaveAttachmentError("""{"code":"ALREADY_SAVED"}"""),
        )
        val uploading =
            assertIs<ArtifactSaveAttachmentOutcome.Failed>(
                parseArtifactSaveAttachmentError("""{"code":"ATTACHMENT_NOT_SAVABLE","details":{"reason":"uploading"}}"""),
            )
        assertEquals(ArtifactAttachmentSaveFailureReason.Uploading, uploading.reason)
        assertTrue(uploading.reason.retryable)

        val tooLarge =
            assertIs<ArtifactSaveAttachmentOutcome.Failed>(
                parseArtifactSaveAttachmentError("""{"code":"ATTACHMENT_NOT_SAVABLE","details":{"reason":"too_large"}}"""),
            )
        assertEquals(ArtifactAttachmentSaveFailureReason.TooLarge, tooLarge.reason)
        assertFalse(tooLarge.reason.retryable)

        val notFound =
            assertIs<ArtifactSaveAttachmentOutcome.Failed>(
                parseArtifactSaveAttachmentError("""{"code":"ATTACHMENT_NOT_FOUND"}"""),
            )
        assertEquals(ArtifactAttachmentSaveFailureReason.NotFound, notFound.reason)
        assertFalse(notFound.reason.retryable)

        val quota =
            assertIs<ArtifactSaveAttachmentOutcome.Failed>(
                parseArtifactSaveAttachmentError("""{"code":"FILE_UPLOAD_QUOTA_EXCEEDED"}"""),
            )
        assertEquals(ArtifactAttachmentSaveFailureReason.UploadQuotaExceeded, quota.reason)
        assertFalse(quota.reason.retryable)

        val generic =
            assertIs<ArtifactSaveAttachmentOutcome.Failed>(
                parseArtifactSaveAttachmentError("""{"code":"INTERNAL_ERROR"}""", traceId = "trace-1"),
            )
        assertEquals(ArtifactAttachmentSaveFailureReason.SaveFailed, generic.reason)
        assertEquals("trace-1", generic.traceId)
        assertTrue(generic.reason.retryable)
    }

    @Test
    fun storeBatchesLookupsInChunksOf50AndSavesAndDropsSynchronously() = runTest {
        val lookupBatches = mutableListOf<List<String>>()
        val saveCalls = mutableListOf<String>()
        val api =
            object : RaftArtifactAttachmentSavesApi {
                override suspend fun attachmentSaves(serverId: String, attachmentIds: List<String>): HomeNetworkResponse {
                    lookupBatches += attachmentIds
                    val body =
                        if ("att-saved" in attachmentIds) {
                            """{"saves":[{"attachmentId":"att-saved","savedAs":{"status":"ok","card":$sampleCardJson}}]}"""
                        } else {
                            """{"saves":[]}"""
                        }
                    return HomeNetworkResponse(code = 200, bodyText = body)
                }

                override suspend fun saveAttachment(serverId: String, attachmentId: String): HomeNetworkResponse {
                    saveCalls += attachmentId
                    return HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"artifact":{"card":$sampleCardJson},"created":true}""",
                    )
                }
            }
        val store = SharedArtifactAttachmentSavesStore(api = api, scope = backgroundScope)
        val sixtyIds = (1..60).map { "att-$it" }
        store.request("srv-1", sixtyIds)
        advanceTimeBy(1)
        runCurrent()

        assertEquals(listOf(50, 10), lookupBatches.map { it.size })

        // Saving updates slice immediately and triggers re-read (`again = true`).
        val outcome = assertIs<ArtifactSaveAttachmentOutcome.Saved>(store.saveAttachment("srv-1", "att-saved"))
        advanceTimeBy(1)
        runCurrent()
        assertTrue(outcome.created)
        assertEquals(listOf("att-saved"), saveCalls)
        val savedRef = assertIs<ArtifactAttachmentSaveRef.Ok>(store.sliceFor("srv-1", listOf("att-saved")).savedByAttachmentId["att-saved"])
        assertEquals("Q4 Report", savedRef.summary.title)
        assertTrue(lookupBatches.any { it == listOf("att-saved") })

        // Dropping server clears cached saves synchronously without waiting on coroutine ticks.
        store.dropServer("srv-1")
        assertTrue(store.sliceFor("srv-1", listOf("att-saved")).savedByAttachmentId.isEmpty())
    }

    @Test
    fun storeReadsErrorBodyTextForNon2xxResponses() = runTest {
        val responses =
            ArrayDeque(
                listOf(
                    HomeNetworkResponse(code = 409, bodyText = null, errorBodyText = """{"code":"ALREADY_SAVED"}"""),
                    HomeNetworkResponse(code = 422, bodyText = null, errorBodyText = """{"code":"ATTACHMENT_NOT_SAVABLE","details":{"reason":"too_large"}}"""),
                    HomeNetworkResponse(code = 403, bodyText = null, errorBodyText = """{"code":"FILE_UPLOAD_QUOTA_EXCEEDED"}"""),
                    HomeNetworkResponse(code = 404, bodyText = null, errorBodyText = """{"code":"ATTACHMENT_NOT_FOUND"}"""),
                )
            )
        val api =
            object : RaftArtifactAttachmentSavesApi {
                override suspend fun attachmentSaves(serverId: String, attachmentIds: List<String>) =
                    HomeNetworkResponse(code = 200, bodyText = """{"saves":[]}""")

                override suspend fun saveAttachment(serverId: String, attachmentId: String) = responses.removeFirst()
            }
        val store = SharedArtifactAttachmentSavesStore(api = api, scope = backgroundScope)

        assertEquals(ArtifactSaveAttachmentOutcome.AlreadySavedHidden, store.saveAttachment("srv-1", "att-hidden"))
        assertNull(store.sliceFor("srv-1", listOf("att-hidden")).attemptsByAttachmentId["att-hidden"])

        val tooLarge = assertIs<ArtifactSaveAttachmentOutcome.Failed>(store.saveAttachment("srv-1", "att-big"))
        assertEquals(ArtifactAttachmentSaveFailureReason.TooLarge, tooLarge.reason)

        val quota = assertIs<ArtifactSaveAttachmentOutcome.Failed>(store.saveAttachment("srv-1", "att-quota"))
        assertEquals(ArtifactAttachmentSaveFailureReason.UploadQuotaExceeded, quota.reason)

        val notFound = assertIs<ArtifactSaveAttachmentOutcome.Failed>(store.saveAttachment("srv-1", "att-gone"))
        assertEquals(ArtifactAttachmentSaveFailureReason.NotFound, notFound.reason)
    }

    @Test
    fun staleInFlightLookupCannotWipeJustSavedRefAndCallerCancellationDoesNotWedgeSaving() = runTest {
        val initialLookupGate = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        var lookupCount = 0
        val api =
            object : RaftArtifactAttachmentSavesApi {
                override suspend fun attachmentSaves(serverId: String, attachmentIds: List<String>): HomeNetworkResponse {
                    lookupCount += 1
                    return if (lookupCount == 1) {
                        initialLookupGate.await()
                        HomeNetworkResponse(code = 200, bodyText = """{"saves":[]}""")
                    } else {
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"saves":[{"attachmentId":"att-1","savedAs":{"status":"ok","card":$sampleCardJson}}]}""",
                        )
                    }
                }

                override suspend fun saveAttachment(serverId: String, attachmentId: String): HomeNetworkResponse {
                    saveGate.await()
                    return HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"artifact":{"card":$sampleCardJson},"created":true}""",
                    )
                }
            }
        val store = SharedArtifactAttachmentSavesStore(api = api, scope = backgroundScope)

        // Start initial GET that stays in flight while the user saves the attachment.
        store.request("srv-1", listOf("att-1"))
        advanceTimeBy(1)
        runCurrent()

        // Start save from a caller job that gets cancelled (simulating row scrolled off screen).
        val callerJob = launch { store.saveAttachment("srv-1", "att-1") }
        advanceTimeBy(1)
        runCurrent()
        assertIs<ArtifactAttachmentSaveAttempt.Saving>(store.sliceFor("srv-1", listOf("att-1")).attemptsByAttachmentId["att-1"])
        callerJob.cancel()

        // Complete the save: must finish on store scope and NOT stay stuck in Saving.
        saveGate.complete(Unit)
        advanceTimeBy(1)
        runCurrent()
        assertNull(store.sliceFor("srv-1", listOf("att-1")).attemptsByAttachmentId["att-1"])
        assertIs<ArtifactAttachmentSaveRef.Ok>(store.sliceFor("srv-1", listOf("att-1")).savedByAttachmentId["att-1"])

        // Now complete the older pre-save GET returning empty saves: must NOT erase the Ok ref.
        initialLookupGate.complete(Unit)
        advanceTimeBy(1)
        runCurrent()
        val afterStale = store.sliceFor("srv-1", listOf("att-1")).savedByAttachmentId["att-1"]
        assertIs<ArtifactAttachmentSaveRef.Ok>(afterStale)
        assertEquals("Q4 Report", afterStale.summary.title)
    }
}
