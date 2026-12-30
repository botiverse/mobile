package build.raft.app.data

import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ActivityChanged
import build.raft.app.model.ActivityDoneRowKind
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.ServerMembershipRemoved
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #wg-mobile-feedback:#402 (Hands 434798e9): a channel/DM row patched by `applyChannelMessageNewPatch`
 * (notably a joint channel row, which sits outside `mergeAnswerByPositionLocked`) moves to the top
 * under `realtimeHighWater` and immediately schedules a background list reconcile. When that lagging
 * page-1 refresh still omits the row, it must stay shown at its timestamp position inside the bounded
 * hold instead of disappearing and reappearing on the next refresh — while still dropping immediately
 * when the user leaves, loses access (404), loses server access, marks Done (locally or remotely),
 * pulls to refresh, or the hold lapses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreHeldChannelLagTest {
    private val olderRow =
        activityItem("channel-older", unreadCount = 1).copy(
            latestActivitySeq = "50",
            readStateLatestActivitySeq = "50",
            lastMessageAt = "2026-12-29T14:20:00Z",
            lastMessagePreview = "older",
        )

    private val jointRow =
        activityItem("joint-1", unreadCount = 2).copy(
            channelKind = ConversationKind.Joint,
            channelType = "joint",
            latestActivitySeq = "10",
            readStateLatestActivitySeq = "10",
            doneFrontierSeq = "10",
            lastMessageId = MessageId("m-10"),
            latestActivityMessageId = MessageId("m-10"),
            lastMessageAt = "2026-12-29T14:00:00Z",
            lastMessagePreview = "old joint",
        )

    private val newerRow =
        activityItem("channel-newer", unreadCount = 1).copy(
            latestActivitySeq = "90",
            readStateLatestActivitySeq = "90",
            lastMessageAt = "2026-12-29T14:35:00Z",
            lastMessagePreview = "newer",
        )

    private fun jointLiveMessage(
        id: String = "m-11",
        seq: Long = 11L,
        body: String = "live joint",
        timestamp: String = "2026-12-29T14:30:32Z",
    ) = SharedActivityIntent.ApplyRealtimeEvent(
        MessageNew(
            message(
                id = id,
                channelId = "joint-1",
                authorId = "user-2",
                body = body,
                timestamp = timestamp,
                seq = seq,
            )
        )
    )

    private fun TestScope.loadedStore(
        snapshots: List<InboxSnapshot>,
        conversations: FakeConversationRepository = FakeConversationRepository(),
        refreshIntervalMillis: Long = 2_500L,
    ): Pair<SharedActivityStore, FakeInboxRepository> {
        val inbox = FakeInboxRepository(initialSnapshots = snapshots)
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                conversationRepository = conversations,
                realtimeBackgroundRefreshIntervalMillis = refreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        // Move past the initial throttle window so the joint message's background reconcile runs immediately.
        advanceTimeBy(refreshIntervalMillis + 1L)
        runCurrent()
        return store to inbox
    }

    private fun TestScope.triggerBackgroundRefresh(
        store: SharedActivityStore,
        refreshIntervalMillis: Long = 2_500L,
    ) {
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(ActivityChanged(ServerId("server-1"), source = "inbox")))
        advanceTimeBy(refreshIntervalMillis + 1L)
        runCurrent()
    }

    @Test
    fun jointChannelBumpedByLiveMessageStaysAtTopAcrossLaggingPage1RefreshThenCatchesUp() = runTest {
        val caughtUpJoint =
            jointRow.copy(
                lastMessageId = MessageId("m-11"),
                latestActivityMessageId = MessageId("m-11"),
                latestActivitySeq = "999",
                lastMessageAt = "2026-12-29T14:30:32Z",
                lastMessagePreview = "live joint (server)",
                unreadCount = 3,
            )
        val (store, inbox) =
            loadedStore(
                listOf(
                    snapshot(listOf(olderRow, jointRow)),
                    // Lagging page-1 refresh triggered by the joint patch omits joint-1.
                    snapshot(listOf(olderRow)),
                    // Follow-up refresh catches up with joint-1 at the live message.
                    snapshot(listOf(caughtUpJoint, olderRow)),
                )
            )
        assertEquals(listOf(olderRow.key, jointRow.key), store.state.value.items.map(InboxItem::key))
        assertEquals(3, store.state.value.totalUnreadCount)

        // Live message patches joint-1 in place and immediately triggers the lagging background refresh.
        store.dispatch(jointLiveMessage())
        runCurrent()
        assertEquals(2, inbox.initialLoadCount, "joint patch schedules immediate background reconcile")

        assertEquals(
            listOf(jointRow.key, olderRow.key),
            store.state.value.items.map(InboxItem::key),
            "held joint channel stays at top instead of disappearing on lagging page-1 refresh"
        )
        assertEquals("live joint", store.state.value.items.first().lastMessagePreview)
        assertEquals(3, store.state.value.items.first().unreadCount)
        assertEquals(4, store.state.value.totalUnreadCount, "totalUnreadCount does not dip while held row is omitted")
        assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest(), "hold remains armed until server catches up")

        // Next refresh includes joint-1 with the live message id: hold clears and canonical row wins.
        triggerBackgroundRefresh(store)
        assertEquals(3, inbox.initialLoadCount)

        assertEquals(listOf(jointRow.key, olderRow.key), store.state.value.items.map(InboxItem::key))
        assertEquals("live joint (server)", store.state.value.items.first().lastMessagePreview)
        assertEquals(4, store.state.value.totalUnreadCount)
        assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest(), "caught-up server answer retires high-water")
    }

    @Test
    fun missingHeldChannelRowSitsAtItsTimestampOrderBelowNewerServedRow() = runTest {
        val (store, inbox) =
            loadedStore(
                listOf(
                    snapshot(listOf(olderRow, jointRow)),
                    // Server returns a row newer than joint-1 (14:35) and one older (14:20), omitting joint-1 (14:30:32).
                    snapshot(listOf(newerRow, olderRow)),
                )
            )

        store.dispatch(jointLiveMessage(timestamp = "2026-12-29T14:30:32Z"))
        runCurrent()
        assertEquals(2, inbox.initialLoadCount)

        assertEquals(
            listOf(newerRow.key, jointRow.key, olderRow.key),
            store.state.value.items.map(InboxItem::key),
            "held row is placed by timestamp below newer served rows and above older ones"
        )
    }

    @Test
    fun missingHeldChannelRowDropsAfterHoldLapsesOrExplicitPullRefresh() = runTest {
        // Case 1: hold lapses past ActivityLocalMutationHoldMillis.
        run {
            val (store, inbox) =
                loadedStore(
                    listOf(
                        snapshot(listOf(olderRow, jointRow)),
                        snapshot(listOf(olderRow)),
                    )
                )
            store.dispatch(jointLiveMessage())
            runCurrent()
            assertEquals(2, inbox.initialLoadCount)
            assertEquals(listOf(jointRow.key, olderRow.key), store.state.value.items.map(InboxItem::key))
            assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

            advanceTimeBy(ActivityLocalMutationHoldMillis + 1L)
            triggerBackgroundRefresh(store)

            assertEquals(3, inbox.initialLoadCount)
            assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key), "lapsed hold drops unlisted row")
            assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest())
        }

        // Case 2: explicit PullRefresh trusts the server answer even inside the hold window.
        run {
            val (store, inbox) =
                loadedStore(
                    listOf(
                        snapshot(listOf(olderRow, jointRow)),
                        snapshot(listOf(olderRow)),
                    )
                )
            store.dispatch(jointLiveMessage())
            runCurrent()
            assertEquals(2, inbox.initialLoadCount)
            assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

            store.dispatch(SharedActivityIntent.PullRefresh)
            runCurrent()

            assertEquals(3, inbox.initialLoadCount)
            assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key), "explicit pull drops unlisted row")
            assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest())
        }
    }

    @Test
    fun leavingHeldChannelDropsItImmediatelyAndLaggingRefreshDoesNotKeepIt() = runTest {
        val (store, inbox) =
            loadedStore(
                listOf(
                    snapshot(listOf(olderRow, jointRow)),
                    // Subsequent background refreshes omit the joint channel.
                    snapshot(listOf(olderRow)),
                )
            )

        store.dispatch(jointLiveMessage())
        runCurrent()
        assertEquals(2, inbox.initialLoadCount)
        assertEquals(listOf(jointRow.key, olderRow.key), store.state.value.items.map(InboxItem::key))
        assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

        // User leaves the joint channel while the realtime high-water hold is active.
        store.dispatch(SharedActivityIntent.ChannelAccessLost(setOf("joint-1")))
        runCurrent()

        assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key), "left channel leaves immediately")
        assertEquals(1, store.state.value.totalUnreadCount)
        assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest(), "leave clears high-water")

        // Background refresh omitting the left channel must not resurrect it.
        triggerBackgroundRefresh(store)
        assertEquals(3, inbox.initialLoadCount)
        assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun revokedChannelAccessOnChannelEvent404DropsHeldRowAndTransientErrorsKeepIt() = runTest {
        for (reason in listOf(RealtimeSocketEvents.ChannelMembersUpdated, RealtimeSocketEvents.ChannelUpdated)) {
            // 404 = access revoked: drops held row immediately and clears high-water.
            run {
                val conversations =
                    FakeConversationRepository().apply {
                        detailResponder = { DataResult.Error(ScreenError("http_404", retryable = false)) }
                    }
                val (store, inbox) =
                    loadedStore(
                        listOf(
                            snapshot(listOf(olderRow, jointRow)),
                            snapshot(listOf(olderRow)),
                        ),
                        conversations = conversations,
                    )

                store.dispatch(jointLiveMessage())
                runCurrent()
                assertEquals(2, inbox.initialLoadCount)
                assertEquals(emptySet(), store.state.value.retainedReadRowKeys, "All filter has no retained read rows")
                assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest(), reason)

                store.dispatch(channelEvent(reason, "joint-1"))
                runCurrent()

                assertEquals(
                    listOf(ChannelId("joint-1") to DataRequestPriority.Background),
                    conversations.detailRequests,
                    "$reason probes channel readability for held high-water row"
                )
                assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key), "404 drops held row ($reason)")
                assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest(), "404 clears high-water ($reason)")

                triggerBackgroundRefresh(store)
                assertEquals(3, inbox.initialLoadCount)
                assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key), "stays gone after refresh ($reason)")
            }

            // Transient 500 is NOT access loss: keeps held row intact across lagging refresh.
            run {
                val conversations =
                    FakeConversationRepository().apply {
                        detailResponder = { DataResult.Error(ScreenError("server_unavailable", retryable = true)) }
                    }
                val (store, _) =
                    loadedStore(
                        listOf(
                            snapshot(listOf(olderRow, jointRow)),
                            snapshot(listOf(olderRow)),
                        ),
                        conversations = conversations,
                    )

                store.dispatch(jointLiveMessage())
                runCurrent()
                store.dispatch(channelEvent(reason, "joint-1"))
                runCurrent()

                assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest(), "500 must not clear high-water ($reason)")
                assertEquals(listOf(jointRow.key, olderRow.key), store.state.value.items.map(InboxItem::key), reason)
            }
        }
    }

    @Test
    fun serverAccessLossAndMarkDoneClearHeldChannelHighWater() = runTest {
        // Server access loss drops the held row and clears high-water.
        run {
            val (store, _) =
                loadedStore(
                    listOf(
                        snapshot(listOf(olderRow, jointRow)),
                        snapshot(listOf(olderRow)),
                    )
                )
            store.dispatch(jointLiveMessage())
            runCurrent()
            assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

            store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(ServerMembershipRemoved(ServerId("server-1"))))
            runCurrent()

            assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key))
            assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest())
        }

        // MarkDone clears high-water so a subsequent lagging refresh does not keep the row.
        run {
            val (store, _) =
                loadedStore(
                    listOf(
                        snapshot(listOf(olderRow, jointRow)),
                        snapshot(listOf(olderRow)),
                    )
                )
            store.dispatch(jointLiveMessage())
            runCurrent()
            assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

            store.dispatch(SharedActivityIntent.MarkDone(store.state.value.items.first { it.key == jointRow.key }))
            runCurrent()

            assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key))
            assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest())
        }
    }

    @Test
    fun remoteDoneOnJointChannelClearsHighWaterSoFollowUpRefreshDropsIt() = runTest {
        // ApplyRemoteDone returns CannotTell for joint rows and schedules a background refresh;
        // clearing realtimeHighWater lets that refresh drop the Done row instead of keeping it for 90s.
        run {
            val (store, inbox) =
                loadedStore(
                    listOf(
                        snapshot(listOf(olderRow, jointRow)),
                        snapshot(listOf(olderRow)),
                    )
                )
            store.dispatch(jointLiveMessage())
            runCurrent()
            assertEquals(2, inbox.initialLoadCount)
            assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

            store.dispatch(SharedActivityIntent.ApplyRemoteDone(channelId = "joint-1", doneFrontierSeq = "11"))
            advanceTimeBy(2_501L)
            runCurrent()

            assertEquals(3, inbox.initialLoadCount)
            assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key))
            assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest())
        }

        // Live activity_done:updated for a joint channel with a position also clears realtimeHighWater.
        run {
            val (store, inbox) =
                loadedStore(
                    listOf(
                        snapshot(listOf(olderRow, jointRow)),
                        snapshot(listOf(olderRow)),
                    )
                )
            store.dispatch(jointLiveMessage())
            runCurrent()
            assertEquals(2, inbox.initialLoadCount)
            assertTrue(jointRow.key in store.realtimeHighWaterKeysForTest())

            store.dispatch(
                SharedActivityIntent.ApplyRealtimeEvent(
                    ActivityDoneUpdated(
                        serverId = ServerId("server-1"),
                        rowKind = ActivityDoneRowKind.Channel,
                        rowId = "joint-1",
                        done = true,
                        position = "11",
                    )
                )
            )
            runCurrent()
            assertFalse(jointRow.key in store.realtimeHighWaterKeysForTest())

            triggerBackgroundRefresh(store)
            assertEquals(3, inbox.initialLoadCount)
            assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key))
        }
    }

    @Test
    fun accessLossInvalidatesOtherCachedFilterSnapshots() = runTest {
        val (store, _) =
            loadedStore(
                listOf(
                    snapshot(listOf(olderRow, jointRow)),
                    snapshot(listOf(olderRow)),
                )
            )
        assertTrue(store.state.value.filterSnapshots[InboxFilter.All]?.items?.any { it.key == jointRow.key } == true)

        // Switch All -> Unread (where joint-1 is not listed), then lose access to joint-1.
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        assertEquals(listOf(olderRow.key), store.state.value.items.map(InboxItem::key))
        assertTrue(store.state.value.filterSnapshots[InboxFilter.All]?.items?.any { it.key == jointRow.key } == true)

        store.dispatch(SharedActivityIntent.ChannelAccessLost(setOf("joint-1")))
        runCurrent()

        assertEquals(
            null,
            store.state.value.filterSnapshots[InboxFilter.All],
            "other filter cache holding the lost channel is invalidated so switching back does not flash it"
        )
    }

    @Test
    fun emptyBackgroundAnswerKeepsOwnMessageHeldRowCountWithoutLockingUnreadFloor() = runTest {
        val readJoint = jointRow.copy(unreadCount = 0, firstUnreadMessageId = null)
        val inbox =
            object : InboxRepository by FakeInboxRepository(listOf(snapshot(listOf(readJoint)))) {
                var calls = 0

                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    calls += 1
                    return if (calls == 1) DataResult.Content(snapshot(listOf(readJoint))) else DataResult.Empty(EmptyReason.NoMessages)
                }
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = 2_500L,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        advanceTimeBy(2_501L)
        runCurrent()

        // Reader's own message patches the joint row (unreadCount = 0, inPlaceUnread = false)
        // and immediately triggers the background reconcile which answers Empty.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(
                        id = "m-own-11",
                        channelId = "joint-1",
                        authorId = "user-1",
                        body = "own live msg",
                        timestamp = "2026-12-29T14:30:32Z",
                        seq = 11L,
                    )
                )
            )
        )
        runCurrent()

        assertEquals(2, inbox.calls)
        assertEquals(listOf(readJoint.key), store.state.value.items.map(InboxItem::key))
        assertEquals(1, store.state.value.totalCount, "totalCount matches kept row even when inPlaceUnread is false")
        assertEquals(0, store.state.value.totalUnreadCount, "0-unread held row does not lock unread floor")
        assertTrue(readJoint.key in store.realtimeHighWaterKeysForTest())
    }

    private fun channelEvent(reason: String, channelId: String): SharedActivityIntent =
        SharedActivityIntent.ApplyRealtimeEvent(
            RealtimeRefreshRequired(
                scope =
                    if (reason == RealtimeSocketEvents.ChannelUpdated) RealtimeRefreshScope.Home
                    else RealtimeRefreshScope.ChannelMembers,
                reason = reason,
                serverId = ServerId("server-1"),
                channelId = ChannelId(channelId),
            )
        )
}
