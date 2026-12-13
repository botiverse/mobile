package build.raft.app.data

import build.raft.app.ActivityCommittedUnfollowHolder
import build.raft.app.ActivityPendingSwipeDone
import build.raft.app.ActivitySwipeDeferredAction
import build.raft.app.ActivitySwipeDoneTransition
import build.raft.app.ActivitySwipeDoneUndoState
import build.raft.app.activityDrawnItems
import build.raft.app.activitySwipeDeferredCommitIntent
import build.raft.app.activitySwipeListedItems
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * raft-design #790 (Jasper and Remy): a thread's Unfollow from Activity (swipe button or menu) takes the
 * row out at once and is only sent when its undo toast ends; Undo sends nothing and shows the row again
 * exactly as it was (unfollowing marks the thread read on the server, so a Follow after it could not).
 * Drives the panel's state machine ([ActivitySwipeDoneUndoState]) against the Activity store and a fake
 * thread API, the way SharedInboxPanel does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreDeferredUnfollowTest {

    private val threadA = threadItem("thread-a", unreadCount = 2).copy(isFollowing = true)
    private val threadB = threadItem("thread-b", unreadCount = 1).copy(isFollowing = true)

    /** The panel: the waiting row, the threads unfollowed while this list is shown, and its commit. */
    private class Panel(val store: SharedActivityStore, val ownerUserId: String = "user-1", val ownerServerId: String = "server-1") {
        var undo = ActivitySwipeDoneUndoState()
        val committedUnfollows = ActivityCommittedUnfollowHolder()

        val listed: List<InboxItem>
            get() {
                val storeItems = store.state.value.items
                return activitySwipeListedItems(storeItems, undo, committedUnfollows.state, storeItems = storeItems)
            }

        fun listedWithPresentedLag(presentedItems: List<InboxItem>): List<InboxItem> {
            val storeItems = store.state.value.items
            val drawn = activityDrawnItems(presentedItems, storeItems)
            return activitySwipeListedItems(drawn, undo, committedUnfollows.state, storeItems = storeItems)
        }

        fun observeStore() {
            committedUnfollows.observe(store.state.value.items)
        }

        fun unfollow(item: InboxItem) =
            apply(undo.swipe(item, ActivitySwipeDeferredAction.Unfollow, ownerUserId, ownerServerId))

        fun done(item: InboxItem) = apply(undo.swipe(item))

        fun undoToast() {
            undo = undo.undo(undo.pending!!.token)
        }

        fun toastEnds() = apply(undo.expire(undo.pending!!.token))

        fun leave() = apply(undo.flush())

        private fun apply(transition: ActivitySwipeDoneTransition) {
            undo = transition.state
            transition.commit?.let(::commit)
        }

        private fun commit(pending: ActivityPendingSwipeDone) {
            val current = store.state.value.items.firstOrNull { it.key == pending.item.key }
            val intent = activitySwipeDeferredCommitIntent(pending, current) ?: return
            if (intent is SharedActivityIntent.UnfollowThread) {
                val key = pending.item.key
                committedUnfollows.dispatch(key)
                store.dispatch(
                    intent.copy(
                        onSettled = { accepted ->
                            committedUnfollows.settle(key, accepted)
                        }
                    )
                )
                return
            }
            store.dispatch(intent)
        }
    }

    @Test
    fun noRequestBeforeTheToastEndsAndExactlyOneAfter() = runTest {
        val conversation = FakeConversationRepository()
        val store =
            activityStore(backgroundScope, FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA)))), conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val panel = Panel(store)

        panel.unfollow(threadA)
        runCurrent()
        assertEquals(emptyList(), conversation.unfollowedThreadChannelIds, "nothing is sent while the toast is up")
        assertEquals(emptyList(), panel.listed, "the row leaves at once")
        assertEquals(2, store.state.value.items.single().unreadCount, "the store's row is untouched while it waits")

        panel.toastEnds()
        runCurrent()
        assertEquals(listOf(ChannelId("thread-a")), conversation.unfollowedThreadChannelIds)
        // All lists unfollowed threads; this list still keeps the row out after the Unfollow lands.
        assertEquals(false, store.state.value.items.single().isFollowing)
        assertEquals(emptyList(), panel.listed)

        // A late timer or a leave afterwards sends nothing more.
        panel.leave()
        runCurrent()
        assertEquals(1, conversation.unfollowedThreadChannelIds.size)
    }

    @Test
    fun undoSendsNothingAndRestoresTheRowExactly() = runTest {
        val conversation = FakeConversationRepository()
        val store =
            activityStore(backgroundScope, FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA)))), conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        val panel = Panel(store)
        val before = panel.listed

        panel.unfollow(threadA)
        val token = panel.undo.pending!!.token
        panel.undoToast()
        // The toast's timer firing after Undo, and leaving the list, commit nothing.
        assertNull(panel.undo.expire(token).commit)
        panel.leave()
        runCurrent()

        assertEquals(emptyList(), conversation.unfollowedThreadChannelIds)
        assertEquals(emptyList(), conversation.followedParentMessageIds, "Undo has nothing to reverse")
        assertEquals(before, panel.listed, "same row, same place, still unread and followed")
        assertEquals(threadA, panel.listed.single())
    }

    /**
     * Web #11687: the Unfollow clears the thread's unread on Home when the person chooses it (before
     * the toast ends); Undo puts it back; a sent Unfollow confirms it, or restores it when it fails.
     */
    @Test
    fun homeLosesTheThreadUnreadAtOnceAndGetsItBackOnUndoOrFailure() = runTest {
        val conversation = FakeConversationRepository()
        val projected = mutableListOf<Pair<String, HomeThreadUnfollowPhase>>()
        val store =
            activityStore(
                backgroundScope,
                FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA, threadB)))),
                conversationRepository = conversation,
                onThreadUnfollowProjection = { projected += it.threadChannelId to it.phase },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val panel = Panel(store)
        // SharedInboxPanel: the Unfollow and its Undo tell Home at once.
        fun unfollow(item: InboxItem) {
            store.dispatch(SharedActivityIntent.ProjectThreadUnfollow(item, HomeThreadUnfollowPhase.Unfollowed))
            panel.unfollow(item)
        }

        unfollow(threadA)
        runCurrent()
        assertEquals(listOf("thread-a" to HomeThreadUnfollowPhase.Unfollowed), projected)
        store.dispatch(SharedActivityIntent.ProjectThreadUnfollow(threadA, HomeThreadUnfollowPhase.Restored))
        panel.undoToast()
        runCurrent()
        assertEquals("thread-a" to HomeThreadUnfollowPhase.Restored, projected.last())

        unfollow(threadA)
        panel.toastEnds()
        runCurrent()
        assertEquals("thread-a" to HomeThreadUnfollowPhase.Confirmed, projected.last())

        conversation.unfollowResult = DataResult.Error(ScreenError(code = "server_unavailable", retryable = true))
        unfollow(threadB)
        panel.toastEnds()
        runCurrent()
        assertEquals(
            listOf("thread-b" to HomeThreadUnfollowPhase.Unfollowed, "thread-b" to HomeThreadUnfollowPhase.Restored),
            projected.takeLast(2),
        )
    }

    @Test
    fun severalUnfollowsInARowEachSendOnce() = runTest {
        val conversation = FakeConversationRepository()
        val store =
            activityStore(
                backgroundScope,
                FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA, threadB)))),
                conversationRepository = conversation,
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val panel = Panel(store)

        panel.unfollow(threadA)
        runCurrent()
        assertEquals(emptyList(), conversation.unfollowedThreadChannelIds)

        // The second Unfollow's toast replaces the first: the first is sent now, the second waits.
        panel.unfollow(threadB)
        runCurrent()
        assertEquals(listOf(ChannelId("thread-a")), conversation.unfollowedThreadChannelIds)
        assertEquals(emptyList(), panel.listed, "both rows are out of the list")

        panel.toastEnds()
        runCurrent()
        assertEquals(listOf(ChannelId("thread-a"), ChannelId("thread-b")), conversation.unfollowedThreadChannelIds)
    }

    @Test
    fun aWaitingUnfollowIsSentOnceWhenTheListIsLeft() = runTest {
        val conversation = FakeConversationRepository()
        val store =
            activityStore(backgroundScope, FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA)))), conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val panel = Panel(store)

        panel.unfollow(threadA)
        panel.leave()
        runCurrent()
        assertEquals(listOf(ChannelId("thread-a")), conversation.unfollowedThreadChannelIds)
    }

    @Test
    fun aWaitingUnfollowFromAnotherServersListWritesNothing() = runTest {
        val conversation = FakeConversationRepository()
        val store =
            activityStore(backgroundScope, FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA)))), conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val otherServerPanel = Panel(store, ownerServerId = "server-2")

        otherServerPanel.unfollow(threadA.copy(key = "thread:elsewhere"))
        otherServerPanel.leave()
        runCurrent()
        assertEquals(emptyList(), conversation.unfollowedThreadChannelIds)
    }

    @Test
    fun aFailedUnfollowShowsTheRowAgain() = runTest {
        val conversation = FakeConversationRepository().apply { unfollowResult = DataResult.Error(ScreenError("offline")) }
        val store =
            activityStore(backgroundScope, FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(threadA)))), conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val panel = Panel(store)

        panel.unfollow(threadA)
        panel.toastEnds()
        runCurrent()
        assertEquals(1, conversation.unfollowedThreadChannelIds.size)
        assertEquals(listOf(threadA.key), panel.listed.map { it.key })
        assertEquals(true, panel.listed.single().isFollowing)
    }

    @Test
    fun pullToRefreshWhileUnfollowInFlightOrLaggingNeverResurrectsThreadAndReleasesWhenCaughtUp() = runTest {
        val gate = CompletableDeferred<Unit>()
        val conversation = FakeConversationRepository().apply { unfollowGate = gate }
        val followedA =
            threadA.copy(
                readStateLatestActivitySeq = "10",
                latestActivitySeq = "10",
                replyCount = 1,
            )
        val caughtUpUnfollowedA =
            followedA.copy(
                isFollowing = false,
                unreadCount = 0,
                firstUnreadMessageId = null,
                hasMention = false,
            )
        val serverMentionRefollowA =
            caughtUpUnfollowedA.copy(
                isFollowing = true,
                unreadCount = 1,
                hasMention = true,
                firstUnreadMessageId = MessageId("mention-reply"),
                latestActivityMessageId = MessageId("mention-reply"),
                readStateLatestActivitySeq = "11",
                latestActivitySeq = "11",
                replyCount = 2,
            )
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(followedA, threadB), totalCount = 2, totalUnreadCount = 3),
                        // Pull-to-refresh while unfollow HTTP request is still in flight: server still serves followedA.
                        snapshot(listOf(followedA, threadB), totalCount = 2, totalUnreadCount = 3),
                        // Pull-to-refresh right after HTTP ack while RisingWave lags: server still serves followedA.
                        snapshot(listOf(followedA, threadB), totalCount = 2, totalUnreadCount = 3),
                        // Server catches up to isFollowing = false -> overlay releases cleanly.
                        snapshot(listOf(caughtUpUnfollowedA, threadB), totalCount = 2, totalUnreadCount = 1),
                        // Later direct @mention on server re-follows the thread -> no stale override blocks it.
                        snapshot(listOf(serverMentionRefollowA, threadB), totalCount = 2, totalUnreadCount = 2),
                    )
            )
        val store = activityStore(backgroundScope, inbox, conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val panel = Panel(store)

        // Commit unfollow on followedA; before runCurrent(), store hasn't processed dispatch yet, and
        // presentedItems still holds followedA -> listed must have zero 1-2 frame flash!
        val stalePresented = store.state.value.items
        panel.unfollow(followedA)
        panel.toastEnds()
        assertEquals(listOf(threadB.key), panel.listedWithPresentedLag(stalePresented).map { it.key })

        runCurrent()
        // Store updated its snapshot, presentedItems is still 1 frame behind -> still zero flash!
        assertEquals(listOf(threadB.key), panel.listedWithPresentedLag(stalePresented).map { it.key })
        panel.observeStore()
        assertEquals(listOf(threadB.key), panel.listedWithPresentedLag(stalePresented).map { it.key })

        // Pull-to-refresh while unfollow HTTP request is still in flight.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val rowDuringInFlightRefresh = store.state.value.items.first { it.key == followedA.key }
        assertEquals(false, rowDuringInFlightRefresh.isFollowing)
        assertEquals(0, rowDuringInFlightRefresh.unreadCount)
        assertEquals(1, store.state.value.totalUnreadCount)
        assertEquals(listOf(threadB.key), panel.listed.map { it.key })

        // Unfollow HTTP request succeeds, then another refresh lands with lagging server data.
        gate.complete(Unit)
        runCurrent()
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val rowDuringLaggingRefresh = store.state.value.items.first { it.key == followedA.key }
        assertEquals(false, rowDuringLaggingRefresh.isFollowing)
        assertEquals(0, rowDuringLaggingRefresh.unreadCount)
        assertEquals(1, store.state.value.totalUnreadCount)
        assertEquals(listOf(threadB.key), panel.listed.map { it.key })

        // Server catches up to isFollowing = false, then a newer @mention refollows it on the server.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(false, store.state.value.items.first { it.key == followedA.key }.isFollowing)

        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        panel.observeStore()
        val refollowedRow = store.state.value.items.first { it.key == followedA.key }
        assertTrue(refollowedRow.isFollowedActivityThread)
        assertTrue(refollowedRow.hasMention)
        assertEquals(listOf(followedA.key, threadB.key), panel.listed.map { it.key })
    }

    @Test
    fun unreadFilterRefreshWhileUnfollowLaggingKeepsRowDroppedAndFailedUnfollowPreservesConcurrentRowChanges() = runTest {
        val gate = CompletableDeferred<Unit>()
        val conversation =
            FakeConversationRepository().apply {
                unfollowGate = gate
                unfollowResult = DataResult.Error(ScreenError("offline"))
            }
        val channelOther = activityItem("channel-other", unreadCount = 3)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(threadA, channelOther), totalCount = 2, totalUnreadCount = 5),
                        // Refresh while unfollow is in flight on Unread filter: server still lists threadA.
                        snapshot(listOf(threadA, channelOther), totalCount = 2, totalUnreadCount = 5),
                        // Refresh triggered after failure rollback: channelOther was already read locally (readOverlay holds it),
                        // and threadA's failed unfollow override was forgotten so threadA comes back followed+unread!
                        snapshot(listOf(threadA, channelOther), totalCount = 2, totalUnreadCount = 5),
                    )
            )
        val store = activityStore(backgroundScope, inbox, conversationRepository = conversation)
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        assertEquals(listOf(threadA.key, channelOther.key), store.state.value.items.map { it.key })

        // Dispatch unfollow on threadA (in flight behind gate).
        val panel = Panel(store)
        panel.unfollow(threadA)
        panel.toastEnds()
        runCurrent()
        assertEquals(listOf(channelOther.key), store.state.value.items.map { it.key })
        assertEquals(1, store.state.value.totalCount)
        assertEquals(3, store.state.value.totalUnreadCount)

        // Refresh while in flight: threadA stays omitted and counts stay lowered.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf(channelOther.key), store.state.value.items.map { it.key })
        assertEquals(1, store.state.value.totalCount)
        assertEquals(3, store.state.value.totalUnreadCount)

        // Concurrent user action while threadA's unfollow is still in flight: mark channelOther read.
        store.dispatch(SharedActivityIntent.MarkRead(channelOther))
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount)

        // Now threadA's unfollow fails: single-key rollback restores threadA (and forgets its follow override)
        // without clobbering channelOther's read state!
        gate.complete(Unit)
        runCurrent()
        val restoredA = store.state.value.items.first { it.key == threadA.key }
        assertEquals(true, restoredA.isFollowing)
        assertEquals(2, restoredA.unreadCount)
        assertEquals(2, store.state.value.totalUnreadCount)
        assertFalse(panel.listed.none { it.key == threadA.key })
    }

    @Test
    fun externalFollowWriteReleasesInFlightUnfollowOverlaySoLaterConfirmDoesNotHold() {
        var now = 1_000L
        val overlay = ActivityThreadFollowOverlay(nowMillis = { now })
        val owner = ActivityOverlayOwner(serverId = "server-1", userId = "user-1")
        val generation = overlay.remember(owner, threadA, following = false)
        assertEquals(false, overlay.overrideForThread(owner, threadA.threadChannelId?.value, threadA.parentMessageId?.value))

        // Person follows from the Thread screen while the Activity unfollow request is still in flight.
        overlay.noteExternalFollowWrite(owner, threadA.threadChannelId!!.value, following = true)
        assertNull(overlay.overrideForThread(owner, threadA.threadChannelId?.value, threadA.parentMessageId?.value))

        // When the older Activity unfollow HTTP response finally arrives, confirm() must not re-arm a 90s hold.
        assertFalse(overlay.confirm(owner, threadA.key, generation))
        assertEquals(ActivityThreadFollowHoldOutcome.NoOverride, overlay.evaluate(owner, threadA, fresh = false))
    }
}
