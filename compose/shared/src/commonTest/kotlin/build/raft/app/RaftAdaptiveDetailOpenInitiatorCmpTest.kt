package build.raft.app

import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftEventBuses
import build.raft.app.data.SharedAdaptiveScrollAnchorStore
import build.raft.app.settings.observe
import build.raft.app.shell.RAFT_ADAPTIVE_DETAIL_OPEN_ACK_EVENT
import build.raft.app.shell.RAFT_ADAPTIVE_DETAIL_OPEN_EVENT
import build.raft.app.shell.RAFT_CMP_MANAGED_EDITOR_REF
import build.raft.app.shell.RaftAdaptiveDetailOpenAck
import build.raft.app.shell.RaftAdaptiveDetailOpenInitiator
import build.raft.app.shell.RaftAdaptiveOpenWindowFact
import build.raft.app.shell.toRaftAdaptiveDetailOpenRequestOrNull
import build.raft.app.thread.SharedThreadComposerDraftSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class RaftAdaptiveDetailOpenInitiatorCmpTest {
    private val launchPayload = WireThreadLaunchPayload(threadId = "chan-1", sourceThreadId = "chan-1")
    private val identity = launchPayload.toRaftAdaptiveDetailIdentity("srv-1")!!
    private val windowFact =
        RaftAdaptiveOpenWindowFact(
            widthPx = 2853,
            heightPx = 2007,
            density = 3f,
            posture = "flat",
            capturedAtMillis = 1_700_000_000_000L,
        )

    @Test
    fun cmpManagedEditorRefCommitsWhenDraftUnchangedAcrossAck() = runTest {
        val eventBus = RaftEventBuses.inProcess()
        val anchorStore = SharedAdaptiveScrollAnchorStore()
        val preparedRefs = mutableListOf<Int?>()
        val committed = mutableListOf<Pair<String, String?>>()
        val ackResponder =
            eventBus.observe(RAFT_ADAPTIVE_DETAIL_OPEN_EVENT, crossProcess = true) { data ->
                val req = data?.toRaftAdaptiveDetailOpenRequestOrNull() ?: return@observe
                eventBus.post(
                    eventName = RAFT_ADAPTIVE_DETAIL_OPEN_ACK_EVENT,
                    eventData =
                        RaftAdaptiveDetailOpenAck(
                            shellInstanceId = req.shellInstanceId,
                            requestId = req.requestId,
                            accepted = true,
                            generation = 7L,
                        ).toJson(),
                    crossProcess = true,
                    source = "test",
                )
            }
        try {
            val snapshot =
                SharedThreadComposerDraftSnapshot(
                    text = "hello duo",
                    draftKey = "chan-1",
                    instanceId = "inst-1",
                    editorNativeRef = RAFT_CMP_MANAGED_EDITOR_REF,
                )
            val initiator =
                RaftAdaptiveDetailOpenInitiator(
                    shellInstanceId = "shell-1",
                    hostId = "pager:thread-1",
                    anchorStore = anchorStore,
                    eventBus = eventBus,
                    nowEpochMillis = { 1_700_000_000_000L },
                    nativeAdaptiveNavigation = { action, requestId, _, expectedRefTag, expectedText ->
                        preparedRefs += expectedRefTag
                        assertEquals("prepare", action)
                        assertEquals("hello duo", expectedText)
                        JSONObject()
                            .put("requestId", requestId)
                            .put("status", "prepared")
                            .put("token", "tok-1")
                            .put(
                                "context",
                                JSONObject()
                                    .put("sourceControllerToken", "src-1")
                                    .put("targetControllerToken", "tgt-1"),
                            )
                    },
                    dispatchAdaptiveCommit = { requestId, token -> committed += requestId to token },
                    dispatchAdaptiveCancel = { _, _ -> },
                    captureLatestDraft = { snapshot },
                    captureAnchor = { null },
                )

            val outcome = initiator.initiate(identity, launchPayload, windowFact, requestId = "req-1")

            assertEquals(RaftAdaptiveDetailOpenInitiator.Outcome.CommitDispatched, outcome)
            assertEquals(listOf<Int?>(RAFT_CMP_MANAGED_EDITOR_REF), preparedRefs)
            assertEquals(listOf<Pair<String, String?>>("req-1" to "tok-1"), committed)
        } finally {
            ackResponder.close()
        }
    }

    @Test
    fun cmpManagedEditorRefCancelsWhenUserTypesDuringAckWindow() = runTest {
        val eventBus = RaftEventBuses.inProcess()
        val anchorStore = SharedAdaptiveScrollAnchorStore()
        var captureCount = 0
        val cancelled = mutableListOf<Pair<String, String?>>()
        val committed = mutableListOf<String>()
        val ackResponder =
            eventBus.observe(RAFT_ADAPTIVE_DETAIL_OPEN_EVENT, crossProcess = true) { data ->
                val req = data?.toRaftAdaptiveDetailOpenRequestOrNull() ?: return@observe
                eventBus.post(
                    eventName = RAFT_ADAPTIVE_DETAIL_OPEN_ACK_EVENT,
                    eventData =
                        RaftAdaptiveDetailOpenAck(
                            shellInstanceId = req.shellInstanceId,
                            requestId = req.requestId,
                            accepted = true,
                            generation = 8L,
                        ).toJson(),
                    crossProcess = true,
                    source = "test",
                )
            }
        try {
            val initiator =
                RaftAdaptiveDetailOpenInitiator(
                    shellInstanceId = "shell-1",
                    hostId = "pager:thread-1",
                    anchorStore = anchorStore,
                    eventBus = eventBus,
                    nowEpochMillis = { 1_700_000_000_000L },
                    nativeAdaptiveNavigation = { _, requestId, _, _, _ ->
                        JSONObject()
                            .put("requestId", requestId)
                            .put("status", "prepared")
                            .put("token", "tok-2")
                            .put(
                                "context",
                                JSONObject()
                                    .put("sourceControllerToken", "src-1")
                                    .put("targetControllerToken", "tgt-1"),
                            )
                    },
                    dispatchAdaptiveCommit = { requestId, _ -> committed += requestId },
                    dispatchAdaptiveCancel = { requestId, token -> cancelled += requestId to token },
                    captureLatestDraft = {
                        captureCount += 1
                        SharedThreadComposerDraftSnapshot(
                            text = if (captureCount == 1) "before" else "before!",
                            draftKey = "chan-1",
                            instanceId = "inst-1",
                            editorNativeRef = RAFT_CMP_MANAGED_EDITOR_REF,
                        )
                    },
                    captureAnchor = { null },
                )

            val outcome = initiator.initiate(identity, launchPayload, windowFact, requestId = "req-2")

            assertEquals(RaftAdaptiveDetailOpenInitiator.Outcome.DraftDrifted, outcome)
            assertTrue(committed.isEmpty())
            assertEquals(listOf<Pair<String, String?>>("req-2" to "tok-2"), cancelled)
        } finally {
            ackResponder.close()
        }
    }
}
