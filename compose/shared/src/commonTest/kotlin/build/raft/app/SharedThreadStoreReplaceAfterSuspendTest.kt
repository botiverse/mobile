package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.pageResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFixtures.localPendingMessage
import build.raft.app.SharedThreadStoreTestFixtures.startLocalSendForCurrentOwner
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.MessageMutationSummary
import build.raft.app.data.MessageReactionSummary
import build.raft.app.data.ThreadMessagesPage
import build.raft.app.data.WireMessage
import build.raft.app.model.MessageNew
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadMessageDeliverySent
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.resolveThreadRouteIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-feedback:#379: loading older messages, a reaction mutation and the gap catch-up each
 * computed their result from a snapshot of the timeline, suspended (the payload cache write reads
 * the reply-cache identity), then replaced the whole timeline with that result. A message sent or
 * received during the suspension vanished until the next refresh. Each test parks the write at
 * that suspension point, lands a local send and a live message, and checks both survive.
 */
class SharedThreadStoreReplaceAfterSuspendTest {
    /**
     * Parks the store at a reply-cache identity capture: the [skip]+1-th capture after [arm] waits
     * on [release]. A capture happens once per `readSession` / cache write.
     */
    private class IdentityCaptureGate(private val dataSource: SharedThreadDataSource) {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        fun arm(skip: Int = 0) {
            var remaining = skip
            dataSource.onReplyCacheIdentitySourceCapturedForTest = {
                if (remaining > 0) {
                    remaining -= 1
                } else {
                    dataSource.onReplyCacheIdentitySourceCapturedForTest = null
                    reached.complete(Unit)
                    release.await()
                }
            }
        }
    }

    private val localSendId = "${ThreadTransientLocalSendIdPrefix}just-sent"

    @Test
    fun aSendAndALiveMessageLandingWhileAnOlderPageIsAppliedSurvive() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api =
            FakeThreadApi(
                bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = true),
                olderBodyText = messagesResponse("older body", id = "m5", seq = 5, historyLimited = false),
            )
        val dataSource = dataSource(api)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))
        assertTrue(store.state.value.payload.canLoadMoreBefore)

        val olderStarted = CompletableDeferred<Unit>()
        val releaseOlder = CompletableDeferred<Unit>()
        api.beforeMessagesStarted = olderStarted
        api.releaseBeforeMessages = releaseOlder
        val olderJob = launch { store.accept(SharedThreadIntent.LoadOlder) }
        olderStarted.await()
        // The page is fetched; the next capture is the cache write between the fetch and the apply.
        val gate = IdentityCaptureGate(dataSource)
        gate.arm()
        releaseOlder.complete(Unit)
        gate.reached.await()
        val parked = store.state.value.payload
        assertEquals("loading", parked.olderMessagesStatus, "precondition: parked between the fetch and the apply")
        assertEquals(listOf("m10"), parked.messages.map { it.id }, "precondition: the older page is not applied yet")

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "live"))))
        gate.release.complete(Unit)
        olderJob.join()

        val payload = store.state.value.payload
        val ids = payload.messages.map { it.id }
        assertTrue("m5" in ids, "the older page is applied: $ids")
        assertTrue("m10" in ids, ids.toString())
        assertTrue("m11" in ids, "the live message that landed during the wait stays: $ids")
        assertTrue(localSendId in ids, "the send made during the wait stays: $ids")
        assertEquals(ThreadMessageDeliverySending, payload.messages.first { it.id == localSendId }.deliveryState)
        assertEquals("idle", payload.olderMessagesStatus)
        scope.cancel()
    }

    @Test
    fun aSendAndALiveMessageLandingWhileAReactionMutationIsAppliedSurvive() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val dataSource = dataSource(api)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))
        assertEquals(listOf("m10"), store.state.value.payload.messages.map { it.id })

        // The mutation reads the session first (one capture), snapshots the timeline, then writes
        // the cache (the second capture): park there.
        val gate = IdentityCaptureGate(dataSource)
        gate.arm(skip = 1)
        val mutationJob =
            launch {
                store.accept(
                    SharedThreadIntent.ApplyMessageMutation(
                        MessageMutationSummary(
                            messageId = "m10",
                            reactions =
                                listOf(
                                    MessageReactionSummary(
                                        emoji = "🔥",
                                        count = 1,
                                        reactorIds = listOf("u2"),
                                        reactorNames = listOf("Cindy"),
                                    ),
                                ),
                        ),
                    ),
                )
            }
        gate.reached.await()

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "live"))))
        gate.release.complete(Unit)
        mutationJob.join()

        val payload = store.state.value.payload
        val ids = payload.messages.map { it.id }
        assertTrue("m11" in ids, "the live message that landed during the wait stays: $ids")
        assertTrue(localSendId in ids, "the send made during the wait stays: $ids")
        assertEquals(listOf("🔥"), payload.messages.first { it.id == "m10" }.reactions.map { it.emoji })
        scope.cancel()
    }

    @Test
    fun aSendAndALiveMessageLandingWhileTheGapCatchUpReplacesTheTimelineSurvive() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        // The anchor (m10) is on neither page and the viewport follows the latest: the newest page
        // replaces the timeline.
        val latestPage = pageResponse(Triple("x10", 10L, "other body"), Triple("m12", 12L, "gap body"))
        api.catchUpBodyTexts.addLast(latestPage)
        api.catchUpBodyTexts.addLast(latestPage)
        val wideStarted = CompletableDeferred<Unit>()
        val releaseWide = CompletableDeferred<Unit>()
        api.catchUpStartedSignals.addLast(CompletableDeferred())
        api.catchUpStartedSignals.addLast(wideStarted)
        api.catchUpReleases.addLast(CompletableDeferred(Unit))
        api.catchUpReleases.addLast(releaseWide)
        val dataSource = dataSource(api)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        val gapCatchUps = store.recordGapRecoveryJobs()
        store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        store.setViewportFollowsLatest(true)

        val catchUpJob = launch { store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq) }
        wideStarted.await()
        // Both pages are fetched once the wide one returns; the next capture is the cache write
        // between the decision and the apply.
        val gate = IdentityCaptureGate(dataSource)
        gate.arm()
        releaseWide.complete(Unit)
        gate.reached.await()
        assertEquals(listOf("m10"), store.state.value.payload.messages.map { it.id }, "precondition: not applied yet")

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        // A live message waits for the catch-up's lock and lands after it.
        val liveJob =
            launch {
                store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m13", seq = 13, body = "live"))))
            }
        gate.release.complete(Unit)
        catchUpJob.join()
        gapCatchUps.joinAll()
        liveJob.join()

        val payload = store.state.value.payload
        val ids = payload.messages.map { it.id }
        assertTrue("x10" in ids && "m12" in ids, "the newest page is shown: $ids")
        assertTrue("m10" !in ids, "the timeline was replaced: $ids")
        assertTrue("m13" in ids, "the live message stays: $ids")
        assertTrue(localSendId in ids, "the send made during the wait stays: $ids")
        assertEquals("idle", payload.newerMessagesStatus)
        scope.cancel()
    }

    @Test
    fun aSentPageWhoseMessageTheTimelineCannotShowKeepsTheLocalSend() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val dataSource = dataSource(api)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))
        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))

        // The response's only row is one this build cannot read: it never reaches the timeline.
        store.accept(
            SharedThreadIntent.ReplaceLocalSendWithSentPage(
                messageId = localSendId,
                page = sentPage(id = "server-sent", messageType = "poll"),
                expectedProvenance = requireNotNull(dataSource.currentReplyCacheProvenance()),
                expectedRoute = store.state.value.payload.resolveThreadRouteIdentity(),
            ),
        )

        val ids = store.state.value.payload.messages.map { it.id }
        assertTrue("server-sent" !in ids, ids.toString())
        assertTrue(localSendId in ids, "the sent message is not on screen, so its local row stays: $ids")
        val localRow = store.state.value.payload.messages.single { it.id == localSendId }
        assertEquals(ThreadMessageDeliverySent, localRow.deliveryState, "the server accepted it: delivered, not sending")
        assertEquals(null, localRow.pendingSendContext, "nothing left for a retry to resend")
        scope.cancel()
    }

    @Test
    fun aSentPageWhoseMessageReachesTheTimelineReplacesTheLocalSend() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val dataSource = dataSource(api)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))
        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))

        store.accept(
            SharedThreadIntent.ReplaceLocalSendWithSentPage(
                messageId = localSendId,
                page = sentPage(id = "server-sent", messageType = "chat"),
                expectedProvenance = requireNotNull(dataSource.currentReplyCacheProvenance()),
                expectedRoute = store.state.value.payload.resolveThreadRouteIdentity(),
            ),
        )

        assertEquals(listOf("m10", "server-sent"), store.state.value.payload.messages.map { it.id })
        scope.cancel()
    }

    private fun kotlinx.coroutines.test.TestScope.dataSource(api: FakeThreadApi): SharedThreadDataSource =
        testSharedThreadDataSource(
            storeScope = backgroundScope,
            networkApi = api,
            sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
        )

    private fun sentPage(id: String, messageType: String): ThreadMessagesPage =
        ThreadMessagesPage(
            messages =
                listOf(
                    WireMessage(
                        id = id,
                        channelId = "channel-1",
                        senderType = "user",
                        senderId = "u1",
                        senderName = "Artin",
                        messageType = messageType,
                        content = "just sent",
                        createdAt = "2026-05-19T16:01:00Z",
                        seq = 11,
                    ),
                ),
            canLoadMoreBefore = null,
            canLoadMoreAfter = null,
        )
}
