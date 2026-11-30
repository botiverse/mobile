package build.raft.app

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.settings.abortSettingsHandsFeedbackImageEditSessions
import build.raft.app.thread.ThreadComposerImageEventBatchAccumulator
import build.raft.app.thread.ThreadComposerImageEventBatchItem
import build.raft.app.thread.ThreadComposerImageEventBatchKey
import build.raft.app.thread.ThreadComposerImageEventBatchOffer
import build.raft.app.thread.key
import build.raft.app.compat.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ThreadComposerImageEventSessionTrackerTest {
    @Test
    fun closeReturnsOnlyPartialSessionsAndRejectsLateTracking() {
        val tracker = ThreadComposerImageEventSessionTracker()
        assertTrue(tracker.track("partial"))
        assertTrue(tracker.track("handoff"))
        assertTrue(tracker.markHandoffStarted("handoff"))
        val closed = tracker.close()
        assertEquals(setOf("partial"), closed.abortSessionIds)
        assertEquals(setOf("handoff"), closed.inFlightSessionIds)
        assertTrue(tracker.isHandoffStarted("handoff"))
        assertFalse(tracker.track("late"))
        assertFalse(tracker.owns("partial"))
        tracker.release("handoff")
        assertFalse(tracker.isHandoffStarted("handoff"))
    }

    @Test
    fun partialThreadSessionSweepRemovesAccumulatorRegistryLedgerAndRefs() {
        val tracker = ThreadComposerImageEventSessionTracker()
        val registry = RaftFilePreviewEphemeralActionRegistry()
        val ledger = RaftFilePreviewEphemeralCleanupLedger(InMemoryRaftKeyValueStore())
        val sessionId = "thread-preview-partial"
        val threadKey = "thread-owner-a"
        val refs =
            mapOf(
                "action-0" to "file:///cache/thread-zero.jpg",
                "action-1" to "file:///cache/thread-one.jpg"
            )
        registry.register(
            sessionId = sessionId,
            threadKey = threadKey,
            actionIds = refs.keys,
            ownedTemporaryFileRefs = refs.values.toSet()
        )
        val prepared =
            requireNotNull(
                registry.prepareDeliveryBatch(
                    sessionId = sessionId,
                    threadKey = threadKey,
                    fileRefByActionId = refs
                )
            )
        ledger.replace(sessionId, prepared.pendingFileRefs)

        val key = ThreadComposerImageEventBatchKey(sessionId, threadKey, "group-a")
        val batches = mutableMapOf<ThreadComposerImageEventBatchKey, ThreadComposerImageEventBatchAccumulator>()
        val accumulator = ThreadComposerImageEventBatchAccumulator(key, expectedCount = 2)
        val payload =
            RaftFilePreviewComposerImageEventPayload(
                previewSessionId = sessionId,
                threadKey = threadKey,
                actionId = "action-0",
                action = "complete",
                fileRef = refs.getValue("action-0"),
                previewUri = refs.getValue("action-0"),
                fileName = "thread-zero.jpg",
                mimeType = "image/jpeg",
                source = RAFT_FILE_PREVIEW_IMAGE_EDITOR_SOURCE,
                compressed = false,
                sizeBytes = 10L,
                groupId = "group-a",
                groupIndex = 0,
                groupTotal = 2,
                replaceAttachmentId = ""
            )
        assertIs<ThreadComposerImageEventBatchOffer.Added>(
            accumulator.offer(ThreadComposerImageEventBatchItem(JSONObject(), payload))
        )
        batches[key] = accumulator
        assertTrue(tracker.track(sessionId))
        val close = tracker.close()
        val retired = mutableMapOf<String, Set<String>>()

        abortThreadComposerImageEventSessions(
            sessionIds = close.abortSessionIds,
            threadKey = threadKey,
            batches = batches,
            registry = registry,
            cleanupLedger = ledger,
            retire = { id, fileRefs -> retired[id] = fileRefs }
        )

        assertTrue(batches.isEmpty())
        assertEquals(refs.values.toSet(), retired.getValue(sessionId))
        assertTrue(registry.activeSessionIds().isEmpty())
        assertTrue(ledger.take(sessionId).isEmpty())
    }

    @Test
    fun duplicateTrackIsIdempotentAndReleaseRemovesOwnership() {
        val tracker = ThreadComposerImageEventSessionTracker()
        assertTrue(tracker.track("session"))
        assertTrue(tracker.track(" session "))
        tracker.release(" session ")
        assertFalse(tracker.owns("session"))
        assertEquals(emptySet(), tracker.close().abortSessionIds)
    }

    @Test
    fun rejectedPreviewRegistrationAbortsTheExactSession() {
        val tracker = ThreadComposerImageEventSessionTracker()
        tracker.close()
        val aborted = mutableListOf<String>()

        assertFalse(
            registerThreadComposerImagePreviewSession(
                sessionId = "late-session",
                tracker = tracker,
                abort = aborted::add
            )
        )
        assertEquals(listOf("late-session"), aborted)
    }

    @Test
    fun emptyOrBlankSessionAbortDoesNotTouchProcessCleanupLedger() {
        val threadRetired = mutableListOf<String>()
        assertEquals(
            emptySet(),
            abortThreadComposerImageEventSessions(
                sessionIds = listOf("", "   "),
                threadKey = "thread-owner-empty",
                batches = mutableMapOf(),
                retire = { id, _ -> threadRetired += id }
            )
        )
        assertEquals(
            emptySet(),
            abortThreadComposerImageEventSessions(
                sessionIds = listOf("valid-session"),
                threadKey = "   ",
                batches = mutableMapOf(),
                retire = { id, _ -> threadRetired += id }
            )
        )
        assertTrue(threadRetired.isEmpty())

        val feedbackRetired = mutableListOf<String>()
        assertEquals(
            emptySet(),
            abortSettingsHandsFeedbackImageEditSessions(
                sessionIds = listOf("", "  "),
                retire = { id, _ -> feedbackRetired += id }
            )
        )
        assertTrue(feedbackRetired.isEmpty())
    }
}
