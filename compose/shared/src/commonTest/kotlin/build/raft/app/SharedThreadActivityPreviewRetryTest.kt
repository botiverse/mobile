package build.raft.app

import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessTrigger
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.thread.ActivityPreviewEllipsis
import build.raft.app.thread.ActivityPreviewMaxLength
import build.raft.app.thread.OfflineStandInRecoveryAction
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadActivityPreviewSilentRetryDelaysMillis
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadActivityOpenSeedSource
import build.raft.app.thread.handleThreadStoreRetryEvent
import build.raft.app.thread.hasActivityCutBody
import build.raft.app.thread.hasFailedActivityPreview
import build.raft.app.thread.offlineStandInRecoveryAction
import build.raft.app.thread.threadMessageMenuCapabilities
import build.raft.app.thread.threadMessageRendersCutMarkdown
import build.raft.app.thread.threadMessageRendersRichBody
import build.raft.app.thread.toThreadReplyMetadata
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.app.thread.withActivityPreviewRetrying
import build.raft.app.thread.withActivityPreviewSettled
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SharedThreadActivityPreviewRetryTest {
    private val truncatedPreview = "${"c".repeat(ActivityPreviewMaxLength)}$ActivityPreviewEllipsis"

    @Test
    fun silentAutoRetrySucceedsOnTransientCanonicalLoadFailureWithoutLeavingLoadFailed() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val store = SharedThreadStore(dataSource = dataSource(api, truncatedSeedSource(), scope), scope = scope)
        try {
            store.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceTimeBy(20L)
            runCurrent()

            // Initial load failed transiently: stays truncated (spinner) while first silent retry is scheduled.
            assertEquals(1, api.channelMessageCalls)
            val afterFirstFailure = store.state.value.payload
            assertEquals("content", afterFirstFailure.status)
            assertFalse(afterFirstFailure.mainLoadFailed)
            assertTrue(afterFirstFailure.backgroundRefreshing)
            assertTrue(afterFirstFailure.messages.single().activityPreviewTruncated)
            assertFalse(afterFirstFailure.messages.single().activityPreviewLoadFailed)

            // Network recovers before the first backoff delay (1500ms) elapses.
            advanceTimeBy(500L)
            runCurrent()
            assertEquals(1, api.channelMessageCalls)
            api.failChannelMessages = false

            advanceTimeBy(SharedThreadActivityPreviewSilentRetryDelaysMillis[0])
            runCurrent()

            assertEquals(2, api.channelMessageCalls)
            val hydrated = store.state.value.payload
            assertEquals("content", hydrated.status)
            assertFalse(hydrated.mainLoadFailed)
            assertFalse(hydrated.backgroundRefreshing)
            assertFalse(hydrated.durableLastKnown)
            assertEquals("network body", hydrated.messages.single().body)
            assertFalse(hydrated.messages.single().activityPreviewTruncated)
            assertFalse(hydrated.messages.single().activityPreviewLoadFailed)
            assertFalse(hydrated.messages.single().hasActivityCutBody())

            advanceUntilIdle()
            assertEquals(2, api.channelMessageCalls)
        } finally {
            store.clear()
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun exhaustingSilentRetriesSettlesToLoadFailedWithoutInfiniteSpinnerOrLeakedCoroutine() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val store = SharedThreadStore(dataSource = dataSource(api, truncatedSeedSource(), scope), scope = scope)
        try {
            store.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceTimeBy(20L)
            runCurrent()
            assertEquals(1, api.channelMessageCalls)
            assertTrue(store.state.value.payload.messages.single().activityPreviewTruncated)

            // Retry 1 fires at 1500ms, still failing -> keeps truncated spinner until retry 2.
            advanceTimeBy(SharedThreadActivityPreviewSilentRetryDelaysMillis[0])
            runCurrent()
            assertEquals(2, api.channelMessageCalls)
            assertTrue(store.state.value.payload.messages.single().activityPreviewTruncated)
            assertFalse(store.state.value.payload.messages.single().activityPreviewLoadFailed)

            // Retry 2 fires after 3000ms -> retries exhausted -> settles to activityPreviewLoadFailed = true.
            advanceTimeBy(SharedThreadActivityPreviewSilentRetryDelaysMillis[1])
            runCurrent()
            assertEquals(3, api.channelMessageCalls)
            val settled = store.state.value.payload
            assertEquals("content", settled.status)
            assertTrue(settled.mainLoadFailed)
            assertFalse(settled.backgroundRefreshing)
            assertFalse(settled.messages.single().activityPreviewTruncated)
            assertTrue(settled.messages.single().activityPreviewLoadFailed)
            assertTrue(settled.messages.single().hasActivityCutBody())
            assertTrue(settled.hasFailedActivityPreview())

            // No further silent retries or leaked coroutines.
            advanceUntilIdle()
            assertEquals(3, api.channelMessageCalls)
        } finally {
            store.clear()
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun backgroundingCancelsPendingSilentRetryAndForegroundReturnAutoRecovers() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val store = SharedThreadStore(dataSource = dataSource(api, truncatedSeedSource(), scope), scope = scope)
        try {
            store.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceTimeBy(20L)
            runCurrent()
            assertEquals(1, api.channelMessageCalls)
            assertTrue(store.state.value.payload.messages.single().activityPreviewTruncated)

            // App goes to background mid-backoff -> cancels pending retry and settles without polling.
            advanceTimeBy(500L)
            store.setAppForeground(false)
            runCurrent()
            val backgrounded = store.state.value.payload
            assertFalse(backgrounded.messages.single().activityPreviewTruncated)
            assertTrue(backgrounded.messages.single().activityPreviewLoadFailed)
            assertFalse(backgrounded.backgroundRefreshing)
            assertTrue(backgrounded.mainLoadFailed)

            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(1, api.channelMessageCalls, "must not retry while backgrounded")

            // Returning to foreground triggers silent canonical recovery automatically.
            api.failChannelMessages = false
            store.setAppForeground(true)
            advanceUntilIdle()

            assertEquals(2, api.channelMessageCalls)
            val recovered = store.state.value.payload
            assertEquals("network body", recovered.messages.single().body)
            assertFalse(recovered.messages.single().activityPreviewTruncated)
            assertFalse(recovered.messages.single().activityPreviewLoadFailed)
            assertFalse(recovered.mainLoadFailed)
            assertFalse(recovered.durableLastKnown)
        } finally {
            store.clear()
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun refreshLatestAndFreshnessReconnectAutoRecoverFailedActivityPreview() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        val api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val store =
            SharedThreadStore(
                dataSource = dataSource(api, truncatedSeedSource(), scope),
                scope = scope,
                freshness = freshness,
                freshnessNowMillis = { 1_000L },
                freshnessLiveConnectionToken = { null },
            )
        try {
            store.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceUntilIdle()
            assertEquals(3, api.channelMessageCalls)
            assertTrue(store.state.value.payload.hasFailedActivityPreview())

            // Case 1: RefreshLatestAfterVisibleMaxSeq (lifecycle visible resume) heals failed preview.
            api.failChannelMessages = false
            store.dispatch(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq)
            advanceUntilIdle()
            assertEquals(4, api.channelMessageCalls)
            assertEquals("network body", store.state.value.payload.messages.single().body)
            assertFalse(store.state.value.payload.hasFailedActivityPreview())
        } finally {
            store.clear()
            scopeJob.cancelAndJoin()
        }

        // Case 2: Realtime reconnect freshness event heals failed preview.
        val reconnectJob = SupervisorJob()
        val reconnectScope = CoroutineScope(reconnectJob + UnconfinedTestDispatcher(testScheduler))
        val reconnectFreshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        val reconnectApi = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val reconnectStore =
            SharedThreadStore(
                dataSource = dataSource(reconnectApi, truncatedSeedSource(), reconnectScope),
                scope = reconnectScope,
                freshness = reconnectFreshness,
                freshnessNowMillis = { 2_000L },
                freshnessLiveConnectionToken = { null },
            )
        try {
            reconnectStore.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceUntilIdle()
            assertTrue(reconnectStore.state.value.payload.hasFailedActivityPreview())

            reconnectApi.failChannelMessages = false
            reconnectStore.setFreshnessObserver(serverId = "server-1", active = true)
            reconnectFreshness.tryEmit(
                RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "server-1", transportEpoch = 2L)
            )
            advanceUntilIdle()

            assertEquals("network body", reconnectStore.state.value.payload.messages.single().body)
            assertFalse(reconnectStore.state.value.payload.hasFailedActivityPreview())
            assertFalse(reconnectStore.state.value.payload.mainLoadFailed)
        } finally {
            reconnectStore.clear()
            reconnectJob.cancelAndJoin()
        }
    }

    @Test
    fun manualRetryIntentReArmsLoadingStateImmediatelyAndHydratesOnReload() = runTest {
        val dispatched = mutableListOf<SharedThreadIntent>()
        assertTrue(handleThreadStoreRetryEvent("retryActivityPreview") { dispatched += it })
        assertEquals(listOf<SharedThreadIntent>(SharedThreadIntent.RetryActivityPreviewHydration), dispatched)

        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val store = SharedThreadStore(dataSource = dataSource(api, truncatedSeedSource(), scope), scope = scope)
        try {
            store.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceUntilIdle()
            assertEquals(3, api.channelMessageCalls)
            assertTrue(store.state.value.payload.messages.single().activityPreviewLoadFailed)
            assertFalse(store.state.value.payload.messages.single().activityPreviewTruncated)

            // Park the manual retry request to verify immediate spinner transition before response lands.
            val retryStarted = CompletableDeferred<Unit>()
            val releaseRetry = CompletableDeferred<Unit>()
            api.failChannelMessages = false
            api.channelMessagesStarted = retryStarted
            api.releaseChannelMessages = releaseRetry

            store.dispatch(SharedThreadIntent.RetryActivityPreviewHydration)
            retryStarted.await()

            val reloading = store.state.value.payload
            assertTrue(reloading.backgroundRefreshing)
            assertTrue(reloading.messages.single().activityPreviewTruncated)
            assertFalse(reloading.messages.single().activityPreviewLoadFailed)
            assertTrue(reloading.messages.single().hasActivityCutBody())

            releaseRetry.complete(Unit)
            advanceUntilIdle()

            assertEquals(4, api.channelMessageCalls)
            val hydrated = store.state.value.payload
            assertEquals("network body", hydrated.messages.single().body)
            assertFalse(hydrated.messages.single().activityPreviewTruncated)
            assertFalse(hydrated.messages.single().activityPreviewLoadFailed)
            assertFalse(hydrated.messages.single().hasActivityCutBody())
            assertFalse(hydrated.mainLoadFailed)
            assertFalse(hydrated.backgroundRefreshing)
        } finally {
            api.releaseChannelMessages?.complete(Unit)
            store.clear()
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun manualRetrySettlesBackToLoadFailedWhenStillOfflineAndClearCancelsPendingRetry() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val store = SharedThreadStore(dataSource = dataSource(api, truncatedSeedSource(), scope), scope = scope)
        try {
            store.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceUntilIdle()
            assertEquals(3, api.channelMessageCalls)
            assertTrue(store.state.value.payload.messages.single().activityPreviewLoadFailed)

            // Explicit manual retry while still offline makes one fresh attempt and settles cleanly.
            store.dispatch(SharedThreadIntent.RetryActivityPreviewHydration)
            advanceUntilIdle()
            assertEquals(4, api.channelMessageCalls)
            assertTrue(store.state.value.payload.messages.single().activityPreviewLoadFailed)
            assertFalse(store.state.value.payload.messages.single().activityPreviewTruncated)
        } finally {
            store.clear()
            scopeJob.cancelAndJoin()
        }

        // Clearing the store while a silent retry is pending cancels it cleanly.
        val clearJob = SupervisorJob()
        val clearScope = CoroutineScope(clearJob + UnconfinedTestDispatcher(testScheduler))
        val clearApi = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val clearStore = SharedThreadStore(dataSource = dataSource(clearApi, truncatedSeedSource(), clearScope), scope = clearScope)
        try {
            clearStore.dispatch(SharedThreadIntent.Start(channelRoute()))
            advanceTimeBy(20L)
            runCurrent()
            assertEquals(1, clearApi.channelMessageCalls)
            advanceTimeBy(500L)
            clearStore.clear()
            advanceUntilIdle()
            assertEquals(1, clearApi.channelMessageCalls, "clear() must cancel pending silent retry")
        } finally {
            clearJob.cancelAndJoin()
        }
    }

    @Test
    fun failedActivityPreviewRequestsOfflineRecoveryAndKeepsCutBodyActionsLocked() {
        val truncated =
            RaftThreadMessageItem(
                id = "m1",
                authorId = "u1",
                authorName = "Artin",
                body = truncatedPreview,
                timestampLabel = "2026-10-23T10:00:00Z",
                activityPreviewSeed = true,
                activityPreviewTruncated = true,
            )
        val failed = truncated.withActivityPreviewSettled()
        val retrying = failed.withActivityPreviewRetrying()
        val hydrated = failed.copy(body = "Full canonical message body", activityPreviewSeed = false, activityPreviewLoadFailed = false)

        assertTrue(failed.activityPreviewLoadFailed)
        assertFalse(failed.activityPreviewTruncated)
        assertTrue(failed.hasActivityCutBody())
        assertTrue(retrying.activityPreviewTruncated)
        assertFalse(retrying.activityPreviewLoadFailed)
        assertTrue(retrying.hasActivityCutBody())

        val failedPayload =
            RaftThreadScreenPayload(
                sourceThreadId = "channel-1",
                status = "content",
                messages = listOf(failed),
                durableLastKnown = false,
                mainLoadFailed = false,
            )
        assertEquals(OfflineStandInRecoveryAction.Refresh, offlineStandInRecoveryAction(failedPayload))

        val slice = failedPayload.toThreadTimelineSlice()
        for (cutMessage in listOf(truncated, failed, retrying)) {
            assertFalse(threadMessageRendersRichBody(cutMessage, richContentEnabled = true))
            assertTrue(threadMessageRendersCutMarkdown(cutMessage, richContentEnabled = true))
            val caps =
                threadMessageMenuCapabilities(
                    message = cutMessage,
                    replyMetadata = cutMessage.toThreadReplyMetadata(),
                    slice = slice,
                    writeActionsEnabled = true,
                )
            assertFalse(caps.copyText, "cut preview must not unlock copyText")
        }
        assertTrue(threadMessageRendersRichBody(hydrated, richContentEnabled = true))
        assertFalse(threadMessageRendersCutMarkdown(hydrated, richContentEnabled = true))
        val hydratedCaps =
            threadMessageMenuCapabilities(
                message = hydrated,
                replyMetadata = hydrated.toThreadReplyMetadata(),
                slice = failedPayload.copy(messages = listOf(hydrated)).toThreadTimelineSlice(),
                writeActionsEnabled = true,
            )
        assertTrue(hydratedCaps.copyText)
    }

    private fun dataSource(
        api: SharedThreadStoreTest.FakeThreadApi,
        source: ThreadActivityOpenSeedSource,
        storeScope: CoroutineScope,
    ): SharedThreadDataSource =
        SharedThreadDataSource(
            threadParseDispatcher = storeScope.testDispatcher(),
            durableDbDispatcher = storeScope.testDispatcher(),
            messageStore = SharedThreadMessageStore(scope = storeScope),
            payloadStore = SharedThreadPayloadStore(scope = storeScope),
            networkApi = api,
            sessionStore = InMemoryRaftAuthSessionStore(ownerA.session),
            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            replyCacheIdentityAuthority = { ownerA },
            activityOpenSeedSource = { source },
        )

    private fun truncatedSeedSource(): ThreadActivityOpenSeedSource =
        ThreadActivityOpenSeedSource(
            ownerServerId = "server-1",
            ownerUserId = "u-a",
            items =
                listOf(
                    InboxItem(
                        key = "channel-channel-1",
                        kind = InboxItemKind.Channel,
                        channelId = ChannelId("channel-1"),
                        channelName = "general",
                        lastMessageId = MessageId("m1"),
                        lastMessagePreview = truncatedPreview,
                        lastMessageAt = "2026-10-23T10:00:00Z",
                        lastMessageSenderId = "u1",
                        lastMessageSenderName = "Artin",
                        lastMessageSenderKind = MemberKind.Human,
                    ),
                ),
        )

    private fun channelRoute(channelId: String = "channel-1"): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "shared-shell-thread-$channelId",
            title = channelId,
            surfaceKind = RaftThreadSurfaceKind.Channel,
            sourceThreadId = channelId,
            status = "loading",
        )

    private val ownerA =
        ThreadReplyCacheIdentitySnapshot(
            session =
                StoredAuthSession(
                    user = StoredAuthUser(id = "u-a", email = "u-a@example.test", displayName = "Owner A"),
                    accessToken = "access-u-a",
                    refreshToken = "refresh-u-a",
                    selectedServerId = "server-1",
                ),
            environmentId = TestThreadEnvironmentId,
            principalId = "u-a",
            serverId = "server-1",
            authGeneration = 1L,
            selectionGeneration = 1L,
        )
}
