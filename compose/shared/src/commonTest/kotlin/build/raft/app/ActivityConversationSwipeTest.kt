package build.raft.app

import build.raft.app.data.ActivityDoneCommitTrigger
import build.raft.app.data.ActivityReappearCause
import build.raft.app.data.ActivitySeqChange
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftActivityMarkAction
import build.raft.app.data.TaskWaitingOnYou
import build.raft.app.data.TaskWaitingVia
import build.raft.app.data.isUnfollowedActivityThread
import build.raft.app.data.SharedActivityIntent
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Rule L (raft-design #562, touch.md#swipe) swipes on the Activity conversation list: policy, eligibility, undo. */
class ActivityConversationSwipeTest {

    private fun row(key: String, seq: String = "41", at: String = "2026-10-20T10:00:00Z") =
        InboxItem(
            key = key,
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ch-$key"),
            channelName = "general",
            latestActivityAt = at,
            doneFrontierSeq = seq,
            doneFrontierSeqPresent = true,
        )

    @Test
    fun doneIsAvailableBySwipeAndInTheLongPressMenuForEveryRow() {
        // Rule L: the row has no Done button; the swipe is never the only way, so Done is in the menu too.
        val rows =
            InboxItemKind.entries.flatMap { kind ->
                listOf(null, true, false).map { following -> row("k-$kind-$following").copy(kind = kind, isFollowing = following) }
            }
        rows.forEach { item ->
            assertTrue(item.activityShowsDoneAction(), "swipe Done for ${item.key}")
            assertTrue("done" in activityContextMenuActionIds(item), "menu Done for ${item.key}")
        }
    }

    @Test
    fun swipeHidesTheRowAndUndoBringsItBackWithoutCommitting() {
        val a = row("a")
        val swiped = ActivitySwipeDoneUndoState().swipe(a)
        assertNull(swiped.commit)
        assertEquals("a", swiped.state.hiddenKey)

        val token = swiped.state.pending!!.token
        val undone = swiped.state.undo(token)
        assertNull(undone.hiddenKey)
        // The toast's timer firing after Undo commits nothing.
        assertNull(undone.expire(token).commit)
    }

    @Test
    fun expiryCommitsOnlyTheCurrentPendingRow() {
        val first = ActivitySwipeDoneUndoState().swipe(row("a")).state
        val staleToken = first.pending!!.token
        // A second swipe commits the first row now and starts its own window.
        val second = first.swipe(row("b"))
        assertEquals("a", second.commit?.item?.key)
        assertEquals("b", second.state.hiddenKey)

        val stale = second.state.expire(staleToken)
        assertNull(stale.commit)
        assertSame(second.state, stale.state)
        // An undo for the older toast does not bring back the newer row either.
        assertEquals("b", second.state.undo(staleToken).hiddenKey)

        val expired = second.state.expire(second.state.pending!!.token)
        assertEquals("b", expired.commit?.item?.key)
        assertNull(expired.state.hiddenKey)
    }

    @Test
    fun flushCommitsAWaitingDoneAndIsANoOpWhenIdle() {
        val pending = ActivitySwipeDoneUndoState().swipe(row("a")).state
        val flushed = pending.flush()
        assertEquals("a", flushed.commit?.item?.key)
        assertNull(flushed.state.hiddenKey)
        assertNull(flushed.state.flush().commit)
    }

    @Test
    fun commitSkipsARowThatMovedOnDuringTheUndoWindow() {
        val swiped = row("a")
        // Same frontier and time: the current copy (newest content) is sent.
        val sameButRead = swiped.copy(unreadCount = 3)
        assertSame(sameButRead, activitySwipeDoneCommitItem(swiped, sameButRead))
        // New activity arrived: nothing is written, the row comes back.
        assertNull(activitySwipeDoneCommitItem(swiped, swiped.copy(doneFrontierSeq = "42")))
        assertNull(activitySwipeDoneCommitItem(swiped, swiped.copy(latestActivityAt = "2026-10-20T10:00:05Z")))
        // No longer presented: still sent; the store decides from the rows it holds.
        assertSame(swiped, activitySwipeDoneCommitItem(swiped, null))
    }

    @Test
    fun evaluateSwipeDoneHandlesFrontierCatchUpCallOffsAndCommitMetadata() {
        val swiped =
            row("a", seq = "10").copy(
                unreadCount = 2,
                latestActivitySeq = "12",
                readStateLatestActivitySeq = "10",
                doneFrontierSeq = "10",
            )
        // Frontier catches up to already-shown seq 12 on a non-joint row -> Commit with frontierCaughtUp=true.
        val caughtUp = swiped.copy(unreadCount = 0, doneFrontierSeq = "12", readStateLatestActivitySeq = "12")
        val catchUpDecision = evaluateActivitySwipeDone(swiped, caughtUp) as ActivitySwipeDoneDecision.Commit
        assertSame(caughtUp, catchUpDecision.item)
        assertTrue(catchUpDecision.frontierCaughtUp)

        val pending = ActivitySwipeDoneUndoState().swipe(swiped, clickedAtMillis = 1_000L).state.pending!!
        assertTrue(pending.wasUnreadAtClick)
        val intent =
            activitySwipeDeferredCommitIntent(
                pending = pending,
                current = caughtUp,
                trigger = ActivityDoneCommitTrigger.ToastClosed,
                nowMillis = 9_000L,
            ) as SharedActivityIntent.MarkDone
        assertEquals(ActivityDoneCommitTrigger.ToastClosed, intent.commitTrigger)
        assertEquals(8_000L, intent.waitMs)
        assertEquals(true, intent.wasUnreadAtClick)
        assertEquals(true, intent.frontierCaughtUp)

        // Frontier past shown seq 12 -> CallOff(CalloffFrontierMoved, Frontier).
        val frontierPast = swiped.copy(doneFrontierSeq = "13", readStateLatestActivitySeq = "13")
        assertEquals(
            ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffFrontierMoved, ActivitySeqChange.Frontier),
            evaluateActivitySwipeDone(swiped, frontierPast),
        )

        // Joint row never catches up frontier -> CallOff(CalloffFrontierMoved, Frontier).
        val jointSwiped = swiped.copy(channelKind = ConversationKind.Joint, channelType = "joint")
        val jointCaughtUp = jointSwiped.copy(doneFrontierSeq = "12", readStateLatestActivitySeq = "12")
        assertEquals(
            ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffFrontierMoved, ActivitySeqChange.Frontier),
            evaluateActivitySwipeDone(jointSwiped, jointCaughtUp),
        )

        // Newer activity during wait: latest only vs both.
        assertEquals(
            ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffNewerActivity, ActivitySeqChange.Latest),
            evaluateActivitySwipeDone(swiped, swiped.copy(latestActivitySeq = "13")),
        )
        assertEquals(
            ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffNewerActivity, ActivitySeqChange.Both),
            evaluateActivitySwipeDone(swiped, swiped.copy(latestActivitySeq = "13", doneFrontierSeq = "13")),
        )
    }

    @Test
    fun systemLineDuringUndoWaitCommitsAsPressedUnlessMentionOrWaitingOrJointOrMismatch() {
        val channelSwiped =
            row("ch", seq = "10").copy(
                unreadCount = 1,
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                doneFrontierSeq = "10",
                doneFrontierSeqPresent = true,
            )
        val channelSystemLine =
            channelSwiped.copy(
                latestActivitySeq = "11",
                readStateLatestActivitySeq = "11",
                doneFrontierSeq = "11",
                lastMessageSenderKind = MemberKind.System,
                hasMention = false,
            )
        assertTrue(activitySwipeDoneOnlySystemLine(channelSwiped, channelSystemLine))
        assertFalse(activitySwipeDoneOnlySystemLine(channelSwiped, channelSystemLine.copy(lastMessageSenderKind = MemberKind.Human)))
        assertFalse(activitySwipeDoneOnlySystemLine(channelSwiped, channelSystemLine.copy(hasMention = true)))
        assertFalse(
            activitySwipeDoneOnlySystemLine(
                channelSwiped.copy(channelKind = ConversationKind.Joint, channelType = "joint"),
                channelSystemLine.copy(channelKind = ConversationKind.Joint, channelType = "joint"),
            ),
        )
        assertFalse(activitySwipeDoneOnlySystemLine(channelSwiped.copy(doneFrontierSeq = "9"), channelSystemLine))
        assertFalse(activitySwipeDoneOnlySystemLine(channelSwiped.copy(readStateLatestActivitySeq = "9"), channelSystemLine))
        assertFalse(
            activitySwipeDoneOnlySystemLine(
                channelSwiped.copy(latestActivitySeq = "0", doneFrontierSeq = "0", readStateLatestActivitySeq = "0"),
                channelSystemLine,
            ),
            "non-positive seq 0 is rejected to match activityDoneRequestFrontier()",
        )

        val threadSwiped =
            thread("t1", following = true).copy(
                latestActivitySeq = "20",
                readStateLatestActivitySeq = "20",
                doneFrontierSeq = "20",
                doneFrontierSeqPresent = true,
                taskWaiting = TaskWaitingOnYou(since = "2026-12-25T10:00:00Z", via = TaskWaitingVia.Assign),
            )
        val threadSystemLine =
            threadSwiped.copy(
                latestActivitySeq = "21",
                readStateLatestActivitySeq = "21",
                doneFrontierSeq = "21",
                latestActivitySenderKind = MemberKind.System,
                hasMention = false,
            )
        assertTrue(activitySwipeDoneOnlySystemLine(threadSwiped, threadSystemLine))
        assertFalse(
            activitySwipeDoneOnlySystemLine(
                threadSwiped,
                threadSystemLine.copy(taskWaiting = TaskWaitingOnYou(since = "2026-12-25T10:05:00Z", via = TaskWaitingVia.Assign)),
            ),
            "new task waiting assignment calls off Done",
        )

        val pending = ActivitySwipeDoneUndoState().swipe(threadSwiped, clickedAtMillis = 2_000L).state.pending!!
        val intent =
            activitySwipeDeferredCommitIntent(
                pending = pending,
                current = threadSystemLine,
                trigger = ActivityDoneCommitTrigger.SystemLine,
                nowMillis = 3_500L,
            ) as SharedActivityIntent.MarkDone
        assertSame(threadSwiped, intent.item, "system_line commits the pressed row, not the unseen system line")
        assertEquals(ActivityDoneCommitTrigger.SystemLine, intent.commitTrigger)
        assertEquals(1_500L, intent.waitMs)
        assertFalse(intent.frontierCaughtUp)
        assertTrue(intent.asPressed)
    }

    private fun thread(key: String, following: Boolean?) =
        InboxItem(
            key = "thread:$key",
            kind = InboxItemKind.Thread,
            channelId = ChannelId(key),
            channelName = "thread",
            threadChannelId = ChannelId(key),
            parentChannelId = ChannelId("mobile"),
            parentChannelName = "mobile",
            parentChannelKind = ConversationKind.Channel,
            parentMessageId = MessageId("parent-$key"),
            isFollowing = following,
        )

    @Test
    fun endSwipeEligibilityMatchesWebInboxContextMenu() {
        // Joined channels and App-bot DMs with a reachable Activity mute, as [activityMuteByChannelId] lists them.
        val mutes =
            mapOf(
                "general" to false,
                "random" to true,
                "dm-app-bot" to false,
                "dm-app-bot-muted" to true,
            )
        data class Case(val name: String, val item: InboxItem, val expected: ActivitySwipeEndAction?)
        listOf(
            Case("followed thread", thread("a", following = true), ActivitySwipeEndAction.UnfollowThread),
            Case("legacy thread (no follow field)", thread("b", following = null), ActivitySwipeEndAction.UnfollowThread),
            Case("unfollowed thread", thread("c", following = false), null),
            Case("joined unmuted channel", row("general").copy(channelId = ChannelId("general")), ActivitySwipeEndAction.MuteActivity),
            Case("already muted channel", row("random").copy(channelId = ChannelId("random")), null),
            Case("unknown or unjoined channel", row("browse").copy(channelId = ChannelId("browse")), null),
            Case("ordinary DM", row("dm").copy(kind = InboxItemKind.DirectMessage, channelId = ChannelId("dm-human")), null),
            Case("unmuted App-bot DM", row("dm-app-bot").copy(kind = InboxItemKind.DirectMessage, channelId = ChannelId("dm-app-bot")), ActivitySwipeEndAction.MuteActivity),
            Case("already muted App-bot DM", row("dm-app-bot-muted").copy(kind = InboxItemKind.DirectMessage, channelId = ChannelId("dm-app-bot-muted")), null),
            Case("mention", row("m").copy(kind = InboxItemKind.MentionAction, channelId = ChannelId("general")), null),
            Case("system", row("s").copy(kind = InboxItemKind.System, channelId = ChannelId("general")), null),
        ).forEach { case ->
            val action = case.item.activitySwipeEndAction(mutes)
            assertEquals(case.expected, action, case.name)
            // The swipe is never the only way: the press-and-hold menu has the same item.
            action?.let { assertTrue(it.menuActionId in activityContextMenuActionIds(case.item, mutes), "menu for ${case.name}") }
        }
    }

    @Test
    fun endSwipeWritesWhatTheMenuDoesAndUndoWritesTheReverse() {
        val followed = thread("a", following = true)
        assertEquals(
            ActivitySwipeEndCommand.Activity(SharedActivityIntent.UnfollowThread(followed)),
            activitySwipeEndApplyCommand(followed, ActivitySwipeEndAction.UnfollowThread),
        )
        assertEquals(
            ActivitySwipeEndCommand.Activity(SharedActivityIntent.FollowThread(followed.copy(isFollowing = false))),
            activitySwipeEndUndoCommand(followed, ActivitySwipeEndAction.UnfollowThread),
        )
        val channel = row("general").copy(channelId = ChannelId("general"))
        assertEquals(ActivitySwipeEndCommand.ChannelMute("general", muted = true), activitySwipeEndApplyCommand(channel, ActivitySwipeEndAction.MuteActivity))
        assertEquals(ActivitySwipeEndCommand.ChannelMute("general", muted = false), activitySwipeEndUndoCommand(channel, ActivitySwipeEndAction.MuteActivity))
        val appBotDm = row("dm-app-bot").copy(kind = InboxItemKind.DirectMessage, channelId = ChannelId("dm-app-bot"), channelName = "github-bot")
        assertEquals(ActivitySwipeEndCommand.ChannelMute("dm-app-bot", muted = true), activitySwipeEndApplyCommand(appBotDm, ActivitySwipeEndAction.MuteActivity))
        assertEquals(ActivitySwipeEndCommand.ChannelMute("dm-app-bot", muted = false), activitySwipeEndUndoCommand(appBotDm, ActivitySwipeEndAction.MuteActivity))
    }

    @Test
    fun theToastNamesTheConversation() {
        assertEquals("#mobile", thread("a", following = true).activitySwipeConversationLabel())
        assertEquals("#launch-week", row("x").copy(channelName = "#launch-week").activitySwipeConversationLabel())
        val dmThread = thread("d", following = true).copy(parentChannelName = "Lagoon", parentChannelKind = ConversationKind.DirectMessage)
        assertEquals("@Lagoon", dmThread.activitySwipeConversationLabel())
        val dmRow = row("dm-bot").copy(kind = InboxItemKind.DirectMessage, channelKind = null, channelName = "github-bot")
        assertEquals("@github-bot", dmRow.activitySwipeConversationLabel())
        assertEquals("@GitHub Bot", dmRow.activitySwipeConversationLabel(resolvedDmPeerName = "GitHub Bot"))
        assertEquals("@Lagoon Bot", dmThread.activitySwipeConversationLabel(resolvedDmPeerName = "Lagoon Bot"))
    }
}

/** raft-design #785: the buttons, their distances, the one open row, the full-Done tick, the 8 s undo. */
class ActivitySwipeButtonsSpecTest {
    private val width = 400f // full Done from 240
    private val button = 72f

    @Test
    fun oneRowIsOpenAtATime() {
        val none = ActivitySwipeOpenRow()
        val a = none.change("a", open = true)
        assertTrue(a.isOpen("a"))
        // Opening (or starting to swipe) another row closes the first.
        val b = a.change("b", open = true)
        assertTrue(b.isOpen("b"))
        assertFalse(b.isOpen("a"))
        // The first row settling closed after that does not close the second.
        assertSame(b, b.change("a", open = false))
        // The open row swiped back (or a button tapped) closes it.
        assertNull(b.change("b", open = false).key)
        // Re-opening the open row keeps the same state.
        assertSame(b, b.change("b", open = true))
    }

    @Test
    fun aTapElsewhereBackOrTheRowLeavingTheListClosesIt() {
        val open = ActivitySwipeOpenRow("a")
        // A pointer down on the open row itself is the row's (its buttons, its own tap-to-close, a drag).
        assertSame(open, open.onPointerDown(insideOpenRow = true))
        // Anywhere else closes it.
        assertNull(open.onPointerDown(insideOpenRow = false).key)
        // Back, a scroll, the long-press menu.
        assertNull(open.close().key)
        val idle = ActivitySwipeOpenRow()
        assertSame(idle, idle.close())
        assertSame(idle, idle.onPointerDown(insideOpenRow = false))
        // The open row was Done (hidden) or filtered out: nothing stays open, so Back is not held.
        assertNull(open.retain(listOf("b", "c")).key)
        assertSame(open, open.retain(listOf("a", "b")))
    }

    // raft-design #793: the swipe toward the end, Read / Unread at the row's start.

    private fun row(key: String) =
        InboxItem(key = key, kind = InboxItemKind.Channel, channelId = ChannelId("ch-$key"), channelName = "general")

    @Test
    fun startButtonIsReadOnAnUnreadRowUnreadOnAReadOneAndNoneWithoutTheMenuToggle() {
        val unread = row("u").copy(unreadCount = 3)
        val read = row("r")
        assertEquals(ActivitySwipeButton.Read, unread.activitySwipeStartButton())
        assertEquals(ActivitySwipeButton.Unread, read.activitySwipeStartButton())
        // An unfollowed thread's menu has no read toggle, so it has no start button either.
        val unfollowed = row("t").copy(kind = InboxItemKind.Thread, unreadCount = 2, isFollowing = false)
        assertTrue(unfollowed.isUnfollowedActivityThread)
        assertNull(unfollowed.activitySwipeStartButton())
        listOf(unread, read, unfollowed).forEach { item ->
            assertEquals("toggle-read" in activityContextMenuActionIds(item), item.activitySwipeStartButton() != null, item.key)
        }
        // The start buttons apply no end action (they are not Done, Unfollow or Mute).
        assertNull(ActivitySwipeButton.Read.endAction)
        assertNull(ActivitySwipeButton.Unread.endAction)
    }

    @Test
    fun theToggleWritesWhatTheMenuDoesAndSendsTheSameAnalytics() {
        val unread = row("u").copy(unreadCount = 3)
        val read = row("r")
        assertEquals(SharedActivityIntent.MarkRead(unread), activityReadToggleIntent(unread))
        assertEquals(SharedActivityIntent.MarkUnread(read), activityReadToggleIntent(read))
        assertEquals(RaftActivityMarkAction.Read, activityReadToggleMarkAction(unread))
        assertEquals(RaftActivityMarkAction.Unread, activityReadToggleMarkAction(read))
        assertEquals("read", activityReadToggleMarkAction(unread).wire)
        assertEquals("unread", activityReadToggleMarkAction(read).wire)
        // Swiping again switches it back: a marked-read row offers Unread, a marked-unread one Read.
        val markedRead = unread.copy(unreadCount = 0)
        assertEquals(ActivitySwipeButton.Unread, markedRead.activitySwipeStartButton())
        assertEquals(SharedActivityIntent.MarkUnread(markedRead), activityReadToggleIntent(markedRead))
        val markedUnread = read.copy(unreadCount = 1)
        assertEquals(ActivitySwipeButton.Read, markedUnread.activitySwipeStartButton())
        assertEquals(SharedActivityIntent.MarkRead(markedUnread), activityReadToggleIntent(markedUnread))
    }
}
