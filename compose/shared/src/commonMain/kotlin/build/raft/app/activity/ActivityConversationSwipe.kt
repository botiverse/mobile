package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.key
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityDoneCommitTrigger
import build.raft.app.data.ActivityReappearCause
import build.raft.app.data.ActivitySeqChange
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftActivityMarkAction
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.loungeAgentDisplayName
import build.raft.app.data.activityDoneRequestFrontier
import build.raft.app.data.readReceiptChannelId
import build.raft.app.data.toInboxDoneFrontier
import build.raft.app.data.compareActivitySeq
import build.raft.app.data.isCanonicalActivitySeq
import build.raft.app.data.isCanonicalPositiveActivitySeq
import build.raft.app.data.isFollowedActivityThread
import build.raft.app.data.isUnfollowedActivityThread
import build.raft.app.data.jointLatestMessageAt
import build.raft.app.data.showsUnread
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftSwipeAction
import build.raft.designsystem.components.RaftSwipeRow
import build.raft.designsystem.components.RaftSwipeSide
import build.raft.designsystem.components.raftSwipeRowSwallowTap
import build.raft.designsystem.gesture.RaftBackSwipeEdgeWidth
import build.raft.designsystem.gesture.LocalRaftScrollInProgress
import build.raft.designsystem.gesture.raftClaimsHorizontalDragFirst
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiPalette
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/*
 * Swipe actions on the Activity conversation-list rows (raft-design #785, responsive.md › Touch screens),
 * as in iOS Mail:
 *
 * - Only toward the start (left in LTR). The row slides away and uncovers a row of buttons at its end:
 *   Done at the outer edge, then the row's other actions inward ([activitySwipeButtons]): Unfollow on a
 *   followed thread, Mute on a joined channel whose Activity isn't muted (the same rows web's
 *   InboxContextMenu offers them to). Each button is [ActivitySwipeButtonWidth] wide and the row's height,
 *   icon over word. Done is solid `success` with ink; the others `fill-muted` with `foreground`.
 * - Released past half the buttons' width the row stays open on them; short of that it springs back
 *   ([activitySwipeReleaseTarget]). Pulled past [ActivitySwipeFullDoneFraction] of the row's width, Done
 *   grows over the whole uncovered area, one threshold buzz plays as it crosses (the design system's
 *   threshold haptic, with hysteresis), and the release applies Done at once.
 * - Open: tapping a button runs its action (Done and Unfollow hide the row behind an 8 s Undo and write
 *   only when it ends; Mute writes at once with an Undo that reverses it). One row is open at a time
 *   ([ActivitySwipeOpenRow], held by the list): a tap anywhere else, a scroll, a swipe back, opening
 *   another row or system Back closes it. A tap on the open row itself closes it rather than opening the
 *   conversation.
 * - Toward the end (right in LTR; raft-design #793): one button at the row's start for the action that
 *   only changes how the row reads ([activitySwipeStartButton]): Read on an unread row, Unread on a read
 *   one, with the menu item's icon (`message-square-check` / `message-square-dot`), `fill-muted` with
 *   `foreground`, the same cell as the end buttons. Same distances: released past half its width it stays
 *   open (tap to act), pulled past [ActivitySwipeFullDoneFraction] the release applies it at once, with the
 *   same buzz ([activitySwipeStartReleaseTarget]). The row stays where it is: no toast, no Undo; swiping
 *   again switches it back. The write is the menu's Mark as read / unread ([activityReadToggleIntent]).
 *   A row whose menu has no read toggle (an unfollowed thread) has no start button.
 *
 * The row has no Done button at rest (artin 2026-10-23). The swipe is never the only way: the press-and-
 * hold menu (Mark as read / unread, Done, Unfollow, Mute Activity) stays. A screen reader can neither
 * swipe nor press and hold, so the row's own accessibility node carries the menu's items as custom
 * actions (raft-design #776 / #777; TalkBack's Actions menu, VoiceOver's Actions rotor), named as in the
 * menu and making the same writes (`activityRowActionWrite`). The uncovered buttons themselves are hidden
 * from accessibility (`clearAndSetSemantics`) so a screen reader doesn't hear them twice.
 *
 * Gesture conflicts:
 *
 * - Edge zones: a drag that starts within the row's edge zone ([activitySwipeEdgeZonesPx]) is never
 *   claimed. At the leading edge that is the largest of [ActivitySwipeMinEdgeInset] (24dp), the platform's
 *   system-gesture inset and, on a host with a full-page back swipe (iOS interactive pop),
 *   [RaftBackSwipeEdgeWidth]; at the trailing edge, the larger of 24dp and the system-gesture inset.
 * - Inside the row, the row claims a drag only on clear horizontal intent ([activitySwipeDragDecision]):
 *   past [activitySwipeClaimThresholdPx] (twice the touch slop, 16-24dp) AND |dx| > [ActivitySwipeDominanceRatio]
 *   (2) x |dy|, toward the start when the row has end buttons or its start button is open, toward the end
 *   when it has a start button or its end buttons are open. Any movement past the touch slop that is not on track for that hands the gesture to the list and
 *   locks the swipe out for the rest of that pointer stream ([ActivitySwipeDragPolicy]).
 * - A touch while the list still flings (LocalRaftScrollInProgress at the down) only stops the list:
 *   the row claims nothing from that gesture, and the list holds the filter pager off it too
 *   (raftHoldsHorizontalDragsWhileScrolling). iOS and RecyclerView do the same (artin, #proj-mobile:34aed863).
 * - Filter pager: the rows sit in the Activity filter TabPager, whose drag would otherwise claim at 1x the
 *   touch slop, before the row's gate (iOS 1.15.5: the list slid toward the next filter, the row never
 *   opened). The row registers [raftClaimsHorizontalDragFirst] with its claim distance (0 in its edge
 *   zones), so over a row the pager waits until the row has claimed or released.
 * - iOS full-page pop: an open row, and every row with a start button, registers a back-swipe region
 *   (without its leading [RaftBackSwipeEdgeWidth] strip), so its own drag toward the end is not taken for a
 *   page pop. A closed row without a start button leaves every drag toward the end to the host.
 *
 * Undo, Done and Unfollow ([ActivitySwipeDeferredAction]): Done is applied by the Activity store
 * (SharedActivityIntent.MarkDone), which has no un-done path for every row kind; Unfollow also marks the
 * thread read on the server, so following it again can't restore it (raft-design #790, Jasper and Remy).
 * So the row is hidden locally and the write is committed when the toast times out, when another row's
 * action is applied, or when the list owner (account, server, filter) goes away; Undo just shows the row
 * again, as it was, and nothing is written. A Done is dropped if the row moved on meanwhile; an Unfollow
 * still applies. This holds for the swipe's Unfollow button and the row menu's Unfollow alike.
 *
 * Undo, Mute: it has an exact reverse (Unmute), so it is written on tap through the same command the row
 * menu uses ([activitySwipeEndApplyCommand]); Undo sends the reverse ([activitySwipeEndUndoCommand]). One
 * toast at a time: a newer action replaces the older toast (a waiting Done or Unfollow is committed first).
 */

/**
 * Tests only: button words without the app's string resources (the iOS simulator test binary does not
 * bundle them). Null in the app.
 */
internal val LocalActivitySwipeButtonTestLabels = staticCompositionLocalOf<((ActivitySwipeButton) -> String)?> { null }

/** How long the undo toast stays (and, for Done, before the Done is committed): 8 s (raft-design #775). */
internal const val ActivitySwipeDoneUndoWindowMillis = 8_000L

/** A row's swipe action besides Done: its Unfollow or Mute button (web InboxContextMenu Unfollow / Mute Activity). */
internal enum class ActivitySwipeEndAction {
    UnfollowThread,
    MuteActivity,
}

/**
 * The Unfollow / Mute button of [this] row, or null for Done only. Same eligibility as web
 * InboxContextMenu (slock packages/web/src/components/thread/InboxContextMenu.tsx):
 *
 * - a followed thread row (`kind == "thread" && isFollowing !== false`): Unfollow. Task conversations are
 *   thread rows there too (`unfollowTaskConversation`, the same `/channels/threads/unfollow` route, and
 *   its Undo follows by the conversation's own id).
 * - a joined channel row or mute-eligible App-bot DM row whose Activity mute is off
 *   (`canToggleActivityMute`): Mute Activity. [mutedByChannelId] holds exactly those conversations
 *   ([activityMuteByChannelId]); an unknown/unjoined channel or non-muteable DM is absent and gets
 *   no Mute button, not a guess.
 * - ordinary DMs (no Activity mute), mention rows (a mute does not hold back a direct mention),
 *   system rows, an unfollowed thread and an already-muted conversation: none.
 */
internal fun InboxItem.activitySwipeEndAction(mutedByChannelId: Map<String, Boolean>): ActivitySwipeEndAction? =
    when {
        isFollowedActivityThread -> ActivitySwipeEndAction.UnfollowThread
        (kind == InboxItemKind.Channel || kind == InboxItemKind.DirectMessage) &&
            mutedByChannelId[channelId.value] == false -> ActivitySwipeEndAction.MuteActivity
        else -> null
    }

/** The menu item that does the same as [this] button (`activityContextMenuActionIds`). */
internal val ActivitySwipeEndAction.menuActionId: String
    get() =
        when (this) {
            ActivitySwipeEndAction.UnfollowThread -> "unfollow-thread"
            ActivitySwipeEndAction.MuteActivity -> "mute-activity"
        }

/** One write an Unfollow / Mute button (or its Undo) makes: an Activity store intent, or the Home channel mute. */
internal sealed interface ActivitySwipeEndCommand {
    data class Activity(val intent: SharedActivityIntent) : ActivitySwipeEndCommand

    data class ChannelMute(val channelId: String, val muted: Boolean) : ActivitySwipeEndCommand
}

/** The button's tap: the same write as the row menu's item. */
internal fun activitySwipeEndApplyCommand(item: InboxItem, action: ActivitySwipeEndAction): ActivitySwipeEndCommand =
    when (action) {
        ActivitySwipeEndAction.UnfollowThread -> ActivitySwipeEndCommand.Activity(SharedActivityIntent.UnfollowThread(item))
        ActivitySwipeEndAction.MuteActivity -> ActivitySwipeEndCommand.ChannelMute(item.channelId.value, muted = true)
    }

/**
 * Undo: the exact reverse (web refollow / unmute). The swiped row is passed as unfollowed, the state
 * the Unfollow left it in, so the store follows it again whether it still lists the row or not.
 */
internal fun activitySwipeEndUndoCommand(item: InboxItem, action: ActivitySwipeEndAction): ActivitySwipeEndCommand =
    when (action) {
        ActivitySwipeEndAction.UnfollowThread ->
            ActivitySwipeEndCommand.Activity(SharedActivityIntent.FollowThread(item.copy(isFollowing = false)))
        ActivitySwipeEndAction.MuteActivity -> ActivitySwipeEndCommand.ChannelMute(item.channelId.value, muted = false)
    }

/** The conversation the Unfollow / Mute toast names: a channel row's channel, a DM row's peer, a Lounge's title, or a thread's parent (`#name` / `@peer`). */
internal fun InboxItem.activitySwipeConversationLabel(
    resolvedDmPeerName: String? = null,
    resolvedLoungeTitle: String? = null,
    formatLoungeTitle: (String?) -> String = ::agentLoungeTitleNow,
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap(),
    liveAgentNamesById: Map<String, String> = emptyMap(),
): String {
    val isDirectMessage =
        if (kind == InboxItemKind.Thread) {
            parentChannelKind == ConversationKind.DirectMessage
        } else {
            kind == InboxItemKind.DirectMessage || channelKind == ConversationKind.DirectMessage
        }
    if (!isDirectMessage) {
        resolvedLoungeTitle?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        val serverLounge = loungeAgent
        if (serverLounge != null) {
            val targetChannelId = (if (kind == InboxItemKind.Thread) parentChannelId ?: channelId else channelId).value
            val liveName =
                serverLounge.resolveLiveDisplayName { agentId ->
                    loungeAgentDisplayName(liveAgentNamesById[agentId])
                        ?: loungeAgentDisplayName(senderProfiles[agentId]?.displayName)
                        ?: RaftAgentLounges.loungeOfAgentAnyServer(agentId)?.displayAgentName?.let(::loungeAgentDisplayName)
                        ?: RaftAgentLounges.loungeAnyServer(targetChannelId)?.takeIf { it.agentId == agentId }?.displayAgentName?.let(::loungeAgentDisplayName)
                }
            return formatLoungeTitle(liveName)
        }
    }
    val name =
        if (kind == InboxItemKind.Thread) {
            (if (isDirectMessage) resolvedDmPeerName?.takeIf { it.isNotBlank() } else null)
                ?: parentChannelName
                ?: channelName
        } else {
            (if (isDirectMessage) resolvedDmPeerName?.takeIf { it.isNotBlank() } else null)
                ?: channelName
        }
    val bare = name.trim().removePrefix("#").removePrefix("@")
    return if (isDirectMessage) "@$bare" else "#$bare"
}

/** One button the swipe uncovers: Done, Unfollow, Mute at the row's end; Read or Unread at its start. */
internal enum class ActivitySwipeButton {
    Done,
    Unfollow,
    Mute,
    Read,
    Unread,
}

/** Which side of the row is open: its start button, or its end buttons (the design system's [RaftSwipeSide]). */
internal typealias ActivitySwipeSide = RaftSwipeSide

/**
 * The button a swipe toward the end uncovers at [this] row's start (raft-design #793): Read on an unread
 * row, Unread on a read one. Null where the row menu has no read toggle (`activityContextMenuActionIds`:
 * an unfollowed thread, whose attention the server zeroes).
 */
internal fun InboxItem.activitySwipeStartButton(hasUnreadAttachedArtifacts: Boolean = false): ActivitySwipeButton? =
    when {
        isUnfollowedActivityThread -> null
        showsUnread || hasUnreadAttachedArtifacts -> ActivitySwipeButton.Read
        else -> ActivitySwipeButton.Unread
    }

/** The menu's Mark as read / unread write for [item] (`toggle-read`), which the start button shares. */
internal fun activityReadToggleIntent(item: InboxItem): SharedActivityIntent =
    if (item.showsUnread) SharedActivityIntent.MarkRead(item) else SharedActivityIntent.MarkUnread(item)

/** The `activity_mark` analytics value of [activityReadToggleIntent] (#3615): `read` or `unread`. */
internal fun activityReadToggleMarkAction(item: InboxItem): RaftActivityMarkAction =
    if (item.showsUnread) RaftActivityMarkAction.Read else RaftActivityMarkAction.Unread

/** The action a non-Done button applies. */
internal val ActivitySwipeButton.endAction: ActivitySwipeEndAction?
    get() =
        when (this) {
            ActivitySwipeButton.Done, ActivitySwipeButton.Read, ActivitySwipeButton.Unread -> null
            ActivitySwipeButton.Unfollow -> ActivitySwipeEndAction.UnfollowThread
            ActivitySwipeButton.Mute -> ActivitySwipeEndAction.MuteActivity
        }

/**
 * The buttons a row's swipe uncovers, from the outer edge inward: Done, then Unfollow and Mute where the
 * row can do them. Empty when the row has no Done and no other action (no swipe at all).
 */
internal fun activitySwipeButtons(doneEnabled: Boolean, endActions: List<ActivitySwipeEndAction>): List<ActivitySwipeButton> =
    buildList {
        if (doneEnabled) add(ActivitySwipeButton.Done)
        if (ActivitySwipeEndAction.UnfollowThread in endActions) add(ActivitySwipeButton.Unfollow)
        if (ActivitySwipeEndAction.MuteActivity in endActions) add(ActivitySwipeButton.Mute)
    }

/**
 * Which row's buttons are open, list-wide (one at a time). Pure; unit-tested. A row that claims a drag
 * becomes the open one at once, so the previously open row closes as the new one starts to slide.
 */
@Immutable
internal data class ActivitySwipeOpenRow(val key: String? = null, val side: ActivitySwipeSide = ActivitySwipeSide.End) {
    fun isOpen(rowKey: String): Boolean = key == rowKey

    /** The side row [rowKey] is open on, or null when it is closed. */
    fun openSide(rowKey: String): ActivitySwipeSide? = side.takeIf { key == rowKey }

    /** Row [rowKey] opened on [side] (or started a swipe), or settled closed. */
    fun change(rowKey: String, open: Boolean, side: ActivitySwipeSide = ActivitySwipeSide.End): ActivitySwipeOpenRow =
        when {
            open -> if (key == rowKey && this.side == side) this else ActivitySwipeOpenRow(rowKey, side)
            key == rowKey -> ActivitySwipeOpenRow(null)
            else -> this
        }

    /** [change] from a side, or null for closed. */
    fun change(rowKey: String, side: ActivitySwipeSide?): ActivitySwipeOpenRow =
        if (side == null) change(rowKey, open = false) else change(rowKey, open = true, side = side)

    /** A tap elsewhere, a scroll, Back, the long-press menu or the list owner going away. */
    fun close(): ActivitySwipeOpenRow = if (key == null) this else ActivitySwipeOpenRow(null)

    /** A pointer went down at a point inside ([insideOpenRow]) or outside the open row: outside closes it. */
    fun onPointerDown(insideOpenRow: Boolean): ActivitySwipeOpenRow = if (insideOpenRow) this else close()

    /** The open row left the list (Done, a filter, a refresh): nothing stays open (nor holds Back). */
    fun retain(listedKeys: Collection<String>): ActivitySwipeOpenRow = if (key != null && key !in listedKeys) close() else this
}

/** What a hidden row waits to write when its toast ends: a Done or a thread's Unfollow (raft-design #790). */
internal enum class ActivitySwipeDeferredAction { Done, Unfollow }

/**
 * A swiped row waiting out its undo window. [listOwnerUserId] / [listOwnerServerId] are the account and
 * server whose list showed it, so an Unfollow written after the filter changed still lands, and only there.
 */
@Immutable
internal data class ActivityPendingSwipeDone(
    val item: InboxItem,
    val token: Long,
    val action: ActivitySwipeDeferredAction = ActivitySwipeDeferredAction.Done,
    val listOwnerUserId: String? = null,
    val listOwnerServerId: String? = null,
    val clickedAtMillis: Long = 0L,
    val wasUnreadAtClick: Boolean = item.unreadCount > 0,
    /** Companion Artifacts grouped under [item] (`activity_artifact_tree_v0`): hidden and committed together. */
    val companionArtifacts: List<InboxItem> = emptyList(),
    /** Snapshot of `doneFrontierSeq` for all Artifacts belonging to [item] at Done-click time. */
    val knownArtifactFrontiers: Map<String, String> = emptyMap(),
)

/** One step of [ActivitySwipeDoneUndoState]: the next state, and the waiting row to commit now, if any. */
internal data class ActivitySwipeDoneTransition(val state: ActivitySwipeDoneUndoState, val commit: ActivityPendingSwipeDone?)

/** How long a sent Done keeps its row out while the Store still lists it (a safety net: the Store normally drops it within frames). */
internal const val ActivitySentDoneHoldMillis: Long = 5_000L

/** A row whose Done was sent: the copy sent, and when ([ActivitySwipeDoneUndoState.sentDone]). */
@Immutable
internal data class ActivitySentDone(val item: InboxItem, val sentAtMillis: Long)

/**
 * At most one swiped Done or Unfollow waits for undo; a newer one commits the older one. Pure; unit-tested.
 *
 * #224 (artin's video): the row Done'd before drew again for one frame when the next Done committed it.
 * The panel let go of the row in the frame it sent the Done, but the Store applies a Done on its own
 * dispatcher, so its list still held the row for a frame or more. So a sent Done keeps its row out
 * ([sentDone]) until the Store's list no longer holds it ([observe]); the Store's row showing newer
 * activity, or [ActivitySentDoneHoldMillis] passing with the Store still holding it (it refused the
 * write), lets it show again.
 */
@Immutable
internal data class ActivitySwipeDoneUndoState(
    val pending: ActivityPendingSwipeDone? = null,
    /** Rows whose Done is sent and that the Store's list has not dropped yet, by key. */
    val sentDone: Map<String, ActivitySentDone> = emptyMap(),
    private val nextToken: Long = 1L,
) {
    /** The row hidden from the list while its Done or Unfollow waits. */
    val hiddenKey: String? get() = pending?.item?.key

    fun swipe(
        item: InboxItem,
        action: ActivitySwipeDeferredAction = ActivitySwipeDeferredAction.Done,
        listOwnerUserId: String? = null,
        listOwnerServerId: String? = null,
        clickedAtMillis: Long = 0L,
        companionArtifacts: List<InboxItem> = emptyList(),
        knownArtifactFrontiers: Map<String, String> = emptyMap(),
    ): ActivitySwipeDoneTransition {
        if (pending?.item?.key == item.key) return ActivitySwipeDoneTransition(this, commit = null)
        return ActivitySwipeDoneTransition(
            copy(
                pending =
                    ActivityPendingSwipeDone(
                        item = item,
                        token = nextToken,
                        action = action,
                        listOwnerUserId = listOwnerUserId,
                        listOwnerServerId = listOwnerServerId,
                        clickedAtMillis = clickedAtMillis,
                        wasUnreadAtClick = item.unreadCount > 0,
                        companionArtifacts = companionArtifacts,
                        knownArtifactFrontiers = knownArtifactFrontiers,
                    ),
                nextToken = nextToken + 1,
            ),
            commit = pending,
        )
    }

    /** Undo: the row comes back and nothing is written. A stale toast's token does nothing. */
    fun undo(token: Long): ActivitySwipeDoneUndoState = if (pending?.token == token) copy(pending = null) else this

    /** The undo window of [token] ran out: commit it. */
    fun expire(token: Long): ActivitySwipeDoneTransition {
        val expiring = pending?.takeIf { it.token == token } ?: return ActivitySwipeDoneTransition(this, commit = null)
        return ActivitySwipeDoneTransition(copy(pending = null), expiring)
    }

    /** Another row's action or the list owner goes away: commit now rather than drop the person's action. */
    fun flush(): ActivitySwipeDoneTransition = ActivitySwipeDoneTransition(copy(pending = null), pending)

    /**
     * The Done of [item] was sent to the Store at [nowMillis]. Set in the same state write that ends its
     * toast, so the row is never let go before the Store's list has dropped it.
     */
    fun doneSent(item: InboxItem, nowMillis: Long): ActivitySwipeDoneUndoState =
        copy(sentDone = sentDone + (item.key to ActivitySentDone(item, nowMillis)))

    /** The sent Done of row [key] was undone (an object row's toast): the row shows again as the Store has it. */
    fun doneUndone(key: String): ActivitySwipeDoneUndoState =
        if (key in sentDone) copy(sentDone = sentDone - key) else this

    /**
     * Whether [row], as the Store lists it now, is out of the list: the waiting row, or a sent Done the
     * Store still lists without newer activity than the person marked Done.
     */
    fun hides(row: InboxItem): Boolean {
        if (row.key == pending?.item?.key) return true
        if (pending?.companionArtifacts?.any { it.key == row.key } == true) return true
        val sent = sentDone[row.key] ?: return false
        return !activitySwipeDoneHasNewerActivity(sent.item, row)
    }

    /**
     * Forgets each sent Done the Store's list ([storeItems]) no longer holds (from then on it is the
     * Store's to list), shows with newer activity, or still holds after [ActivitySentDoneHoldMillis].
     */
    fun observe(storeItems: List<InboxItem>, nowMillis: Long): ActivitySwipeDoneUndoState {
        if (sentDone.isEmpty()) return this
        val storeByKey = storeItems.associateBy(InboxItem::key)
        val next =
            sentDone.filter { (key, sent) ->
                val row = storeByKey[key]
                row != null &&
                    !activitySwipeDoneHasNewerActivity(sent.item, row) &&
                    nowMillis - sent.sentAtMillis < ActivitySentDoneHoldMillis
            }
        return if (next.size == sentDone.size) this else copy(sentDone = next)
    }

    /** When the oldest sent Done's hold runs out, or null with none. */
    fun nextSentDoneExpiryMillis(): Long? = sentDone.values.minOfOrNull { it.sentAtMillis + ActivitySentDoneHoldMillis }
}

/** Snapshots `doneFrontierSeq` for all Artifacts belonging to [parent] present in [storeItems]. */
internal fun activityKnownArtifactFrontiersForParent(
    parent: InboxItem,
    storeItems: List<InboxItem>,
): Map<String, String> {
    val parentKind = parent.kind
    if (parentKind != InboxItemKind.Channel && parentKind != InboxItemKind.DirectMessage && parentKind != InboxItemKind.Thread) {
        return emptyMap()
    }
    val parentChannelId = parent.channelId.value
    val parentThreadId = (parent.threadChannelId ?: parent.channelId).value
    val result = HashMap<String, String>()
    for (candidate in storeItems) {
        if (candidate.kind != InboxItemKind.Object) continue
        val obj = candidate.activityObject ?: continue
        if (obj.objectKind != "artifact") continue
        val belongs =
            when (parentKind) {
                InboxItemKind.Thread -> obj.homeThreadChannelId == parentThreadId
                InboxItemKind.Channel -> obj.homeKind == "channel" && obj.homeChannelId == parentChannelId && obj.homeThreadChannelId == null
                InboxItemKind.DirectMessage -> obj.homeKind == "dm" && obj.homeChannelId == parentChannelId && obj.homeThreadChannelId == null
                else -> false
            }
        if (belongs) result[candidate.key] = obj.doneFrontierSeq
    }
    return result
}

/**
 * `activity_artifact_tree_v0` (Kirby rule #6, `slock#20319` `useActivitySwipeActions.ts`):
 * returns true when an attached Artifact's `doneFrontierSeq` advanced, or a brand-new unread
 * Artifact belonging to [pending]'s conversation arrived during the 8s Undo window (ignoring
 * independently pinned Artifacts on `All`, muted home channels, unfollowed threads, and whenever
 * `activity_artifact_tree_v0` is OFF), so the pending Done must be called off.
 */
internal fun activitySwipeDoneHasNewArtifactNews(
    pending: ActivityPendingSwipeDone,
    storeItems: List<InboxItem>,
    pinnedKeys: Set<String>,
    onAll: Boolean,
    enabled: Boolean = true,
    mutedChannelIds: Set<String> = emptySet(),
): Boolean {
    if (!enabled) return false
    if (pending.action != ActivitySwipeDeferredAction.Done) return false
    val parent = pending.item
    val parentKind = parent.kind
    if (parentKind != InboxItemKind.Channel && parentKind != InboxItemKind.DirectMessage && parentKind != InboxItemKind.Thread) {
        return false
    }
    if (parentKind == InboxItemKind.Thread && parent.isFollowing == false) return false
    val parentChannelId = parent.channelId.value
    val parentThreadId = (parent.threadChannelId ?: parent.channelId).value
    val baselineByKey = pending.companionArtifacts.associateBy(InboxItem::key)
    for (candidate in storeItems) {
        if (candidate.kind != InboxItemKind.Object) continue
        val obj = candidate.activityObject ?: continue
        if (obj.objectKind != "artifact") continue
        if (obj.homeChannelId != null && obj.homeChannelId in mutedChannelIds) continue
        if (onAll && candidate.key in pinnedKeys) continue
        val baseline = baselineByKey[candidate.key]
        if (baseline != null) {
            val baseSeq = baseline.activityObject?.doneFrontierSeq.orEmpty()
            val curSeq = obj.doneFrontierSeq
            if (curSeq.isNotBlank() && baseSeq.isNotBlank() && curSeq != baseSeq) {
                return true
            }
            continue
        }
        val knownSeq = pending.knownArtifactFrontiers[candidate.key]
        if (knownSeq != null) {
            val curSeq = obj.doneFrontierSeq
            if (curSeq.isNotBlank() && knownSeq.isNotBlank() && curSeq != knownSeq) {
                return true
            }
            continue
        }
        if (candidate.unreadCount <= 0) continue
        val belongs =
            when (parentKind) {
                InboxItemKind.Thread -> obj.homeThreadChannelId == parentThreadId
                InboxItemKind.Channel -> obj.homeKind == "channel" && obj.homeChannelId == parentChannelId && obj.homeThreadChannelId == null
                InboxItemKind.DirectMessage -> obj.homeKind == "dm" && obj.homeChannelId == parentChannelId && obj.homeThreadChannelId == null
                else -> false
            }
        if (belongs) return true
    }
    return false
}

/**
 * The rows the list draws: the presented rows ([presentedOrder], which keep their slots and content and
 * hold new rows behind the "new updates" pill until adopted, so the top edge settles in the same frame as
 * a change: SharedInboxPanel settleTopEdge) that the Store still lists now ([storeItems]). A row the
 * Store dropped (a Done, a refresh) is never drawn a frame late from the presented copy, in stable order
 * too while new rows wait, and also when it was the last row. So the drawn rows are always a subset of
 * the Store's list.
 */
internal fun activityDrawnItems(presentedOrder: List<InboxItem>, storeItems: List<InboxItem>): List<InboxItem> {
    if (presentedOrder.isEmpty() || presentedOrder === storeItems) return presentedOrder
    // The list is only shown for a loaded Store list (SharedActivityPanelContent): empty is loaded-empty.
    if (storeItems.isEmpty()) return emptyList()
    val storeKeys = storeItems.mapTo(HashSet(), InboxItem::key)
    return if (presentedOrder.all { it.key in storeKeys }) presentedOrder else presentedOrder.filter { it.key in storeKeys }
}

/**
 * Per-visit tracking of threads unfollowed from this Activity list (zero wall-clock timers):
 * - [dispatchedKeys]: Unfollow intents sent to the Store whose pre-projection gap has not yet been
 *   observed in `storeItems` (`!storeRow.isFollowedActivityThread` or row dropped) nor rejected.
 * - [committedKeys]: threads unfollowed during this visit (`web unfollowedKeys`), kept out of this
 *   list while the Store keeps them unfollowed (so `All` / `Pinned` do not put the unfollowed row
 *   back), and shown again if the Unfollow fails or the thread is followed again.
 */
@Immutable
internal data class ActivityCommittedUnfollowState(
    val committedKeys: Set<String> = emptySet(),
    val dispatchedKeys: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = committedKeys.isEmpty() && dispatchedKeys.isEmpty()

    /** Records an Unfollow sent to the Store in the same write that clears its Undo toast. */
    fun dispatch(key: String): ActivityCommittedUnfollowState =
        copy(
            committedKeys = committedKeys + key,
            dispatchedKeys = dispatchedKeys + key,
        )

    /**
     * Settles [key] when the Store's mutation request completes, no-ops, or is rejected:
     * - `keepCommitted == false`: clears both [dispatchedKeys] and [committedKeys] immediately so even
     *   a same-turn failure restores the row without waiting for any timer.
     * - `keepCommitted == true`: clears [dispatchedKeys] if not already cleared by [observe];
     *   [committedKeys] keeps the unfollowed row out while the Store's row remains unfollowed.
     */
    fun settle(key: String, keepCommitted: Boolean): ActivityCommittedUnfollowState =
        if (!keepCommitted) {
            if (key !in committedKeys && key !in dispatchedKeys) {
                this
            } else {
                copy(committedKeys = committedKeys - key, dispatchedKeys = dispatchedKeys - key)
            }
        } else {
            if (key !in dispatchedKeys) this else copy(dispatchedKeys = dispatchedKeys - key)
        }

    /**
     * Advances [dispatchedKeys] once [storeItems] reflects that the Store either dropped the row
     * or projected `isFollowing = false`, and drops any non-dispatched [committedKeys] entry that
     * the Store now lists as followed again (re-followed or rolled back).
     */
    fun observe(storeItems: List<InboxItem>): ActivityCommittedUnfollowState {
        if (isEmpty) return this
        val storeByKey = storeItems.associateBy(InboxItem::key)
        val nextDispatched =
            if (dispatchedKeys.isEmpty()) {
                dispatchedKeys
            } else {
                dispatchedKeys.filterTo(LinkedHashSet()) { key ->
                    storeByKey[key]?.isFollowedActivityThread == true
                }
            }
        val nextCommitted =
            committedKeys.filterTo(LinkedHashSet()) { key ->
                key in nextDispatched || storeByKey[key]?.isFollowedActivityThread != true
            }
        if (nextDispatched == dispatchedKeys && nextCommitted == committedKeys) return this
        return copy(committedKeys = nextCommitted, dispatchedKeys = nextDispatched)
    }

    /**
     * Whether [itemKey] is hidden from the list given [storeRow] (the Store's live row, not the
     * 1-frame-lagging `presentedItems` copy): hidden while [itemKey] is in [dispatchedKeys], or
     * while [itemKey] is in [committedKeys] and the Store's current row is not followed.
     */
    fun hides(itemKey: String, storeRow: InboxItem?): Boolean =
        when {
            itemKey in dispatchedKeys -> true
            itemKey in committedKeys -> storeRow == null || !storeRow.isFollowedActivityThread
            else -> false
        }
}

/** Thread-safe Compose snapshot state holder for [ActivityCommittedUnfollowState]. */
@Stable
internal class ActivityCommittedUnfollowHolder {
    private val lock = SynchronizedObject()
    var state by mutableStateOf(ActivityCommittedUnfollowState())
        private set

    fun dispatch(key: String) {
        synchronized(lock) {
            state = state.dispatch(key)
        }
    }

    fun settle(key: String, keepCommitted: Boolean) {
        synchronized(lock) {
            val next = state.settle(key, keepCommitted)
            if (next !== state) state = next
        }
    }

    fun observe(storeItems: List<InboxItem>) {
        synchronized(lock) {
            val next = state.observe(storeItems)
            if (next !== state) state = next
        }
    }
}

/**
 * The rows the list shows: the [drawn] rows without those [done] holds out
 * ([ActivitySwipeDoneUndoState.hides]), and without a thread unfollowed here ([committedUnfollowKeys])
 * while it stays unfollowed (a failed or reversed Unfollow shows it again).
 */
internal fun activitySwipeListedItems(
    drawn: List<InboxItem>,
    done: ActivitySwipeDoneUndoState,
    committedUnfollowKeys: Set<String>,
    storeItems: List<InboxItem> = drawn,
): List<InboxItem> =
    activitySwipeListedItems(
        drawn = drawn,
        done = done,
        unfollows = ActivityCommittedUnfollowState(committedKeys = committedUnfollowKeys),
        storeItems = storeItems,
    )

/**
 * The rows the list shows: the [drawn] rows without those [done] holds out
 * ([ActivitySwipeDoneUndoState.hides]), and without a thread unfollowed here ([unfollows])
 * evaluated against [storeItems] so neither the pre-projection Store hop nor the 1-frame
 * `presentedItems` content lag flashes the unfollowed row back on screen.
 */
internal fun activitySwipeListedItems(
    drawn: List<InboxItem>,
    done: ActivitySwipeDoneUndoState,
    unfollows: ActivityCommittedUnfollowState,
    storeItems: List<InboxItem> = drawn,
): List<InboxItem> {
    if (done.pending == null && done.sentDone.isEmpty() && unfollows.isEmpty) return drawn
    val storeByKey = if (unfollows.isEmpty) emptyMap() else storeItems.associateBy(InboxItem::key)
    return drawn.filterNot { item ->
        done.hides(item) || unfollows.hides(item.key, storeByKey[item.key])
    }
}

/**
 * Whether the Store takes [item] out of its list when its Done is sent (SharedActivityStore.markDone): a
 * row with a usable Done frontier and a channel to write to, or a mention action (local only). For any
 * other row the Store refuses the write and keeps the row, so the list does not hold it out either.
 */
internal fun activityDoneRemovesStoreRow(item: InboxItem): Boolean =
    item.kind == InboxItemKind.MentionAction ||
        (item.activityDoneRequestFrontier().toInboxDoneFrontier() != null && item.readReceiptChannelId() != null)

/** Outcome of comparing a waiting Done row against the store's current copy of that row. */
internal sealed interface ActivitySwipeDoneDecision {
    data class Commit(val item: InboxItem, val frontierCaughtUp: Boolean) : ActivitySwipeDoneDecision

    data class CallOff(val cause: ActivityReappearCause, val seqChanged: ActivitySeqChange) : ActivitySwipeDoneDecision
}

/** Which of a conversation row's seqs differ between the copy swiped and the one listed now (web `swipeDoneSeqChange`). */
internal fun activitySwipeDoneSeqChange(swiped: InboxItem, current: InboxItem?): ActivitySeqChange {
    if (
        current == null ||
        swiped.kind == InboxItemKind.MentionAction ||
        current.kind == InboxItemKind.MentionAction ||
        swiped.kind == InboxItemKind.Object ||
        current.kind == InboxItemKind.Object ||
        swiped.kind == InboxItemKind.System ||
        current.kind == InboxItemKind.System
    ) {
        return ActivitySeqChange.None
    }
    val latest = current.latestActivitySeq != swiped.latestActivitySeq
    val frontier = current.doneFrontierSeq != swiped.doneFrontierSeq
    return when {
        latest && frontier -> ActivitySeqChange.Both
        latest -> ActivitySeqChange.Latest
        frontier -> ActivitySeqChange.Frontier
        else -> ActivitySeqChange.None
    }
}

/** Whether [current] has activity newer than what the person saw on [swiped] (web `swipeDoneHasNewerActivity`). */
internal fun activitySwipeDoneHasNewerActivity(swiped: InboxItem, current: InboxItem): Boolean {
    if (
        swiped.kind == InboxItemKind.MentionAction ||
        current.kind == InboxItemKind.MentionAction ||
        swiped.kind == InboxItemKind.Object ||
        current.kind == InboxItemKind.Object ||
        swiped.kind == InboxItemKind.System ||
        current.kind == InboxItemKind.System
    ) {
        return false
    }
    if (swiped.isJointActivityRow() || current.isJointActivityRow()) {
        // #raft-architecture:#67: joint rows compare by message anchor + server createdAt, never by seq.
        val swipedAnchor = swiped.jointSwipeAnchor()
        val currentAnchor = current.jointSwipeAnchor()
        if (swipedAnchor != null && currentAnchor != null && swipedAnchor == currentAnchor) {
            return false
        }
        val swipedAt = parseRaftTimestampEpochMillisOrNull(swiped.jointLatestMessageAt())
        val currentAt = parseRaftTimestampEpochMillisOrNull(current.jointLatestMessageAt())
        return when {
            // Different message whose order cannot be told (same ms or missing time) calls off Done so
            // no message is ever hidden silently (matches web swipeDoneHasNewerActivity, slock#19239).
            // Anchorless rows (both anchors null) still require strictly newer time so (row, row) stays false.
            swipedAt != null && currentAt != null ->
                if (currentAnchor != swipedAnchor) currentAt >= swipedAt else currentAt > swipedAt
            else -> currentAnchor != swipedAnchor || current.jointLatestMessageAt() != swiped.jointLatestMessageAt()
        }
    }
    val swipedSeq = swiped.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
    val currentSeq = current.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
    return if (swipedSeq != null || currentSeq != null) {
        compareActivitySeq(currentSeq, swipedSeq) > 0
    } else {
        (current.latestActivityAt ?: current.lastMessageAt) != (swiped.latestActivityAt ?: swiped.lastMessageAt)
    }
}

private fun InboxItem.jointSwipeAnchor() =
    if (kind == InboxItemKind.Thread) {
        latestActivityMessageId ?: lastMessageId ?: parentMessageId
    } else {
        lastMessageId ?: latestActivityMessageId ?: parentMessageId
    }

/**
 * #wg-mobile-sync:#619 (slock #20071, web `swipeDoneOnlySystemLine`):
 * True when [current] has newer activity than [swiped], its newest message is a system line, and
 * nothing on [current] says it concerns the viewer (no `@mention`, no new `taskWaiting` assignment,
 * not a joint row, and the swiped row's `doneFrontierSeq` and `readStateLatestActivitySeq` both
 * matched `latestActivitySeq`). In that case Done is written immediately at the pressed position
 * (`asPressed = true`) for the server to judge, rather than called off during the 8 s Undo wait.
 */
internal fun activitySwipeDoneOnlySystemLine(swiped: InboxItem, current: InboxItem): Boolean {
    if (
        swiped.kind == InboxItemKind.MentionAction ||
        current.kind == InboxItemKind.MentionAction ||
        swiped.kind == InboxItemKind.Object ||
        current.kind == InboxItemKind.Object ||
        swiped.kind == InboxItemKind.System ||
        current.kind == InboxItemKind.System
    ) {
        return false
    }
    if (swiped.isJointActivityRow() || current.isJointActivityRow() || !activitySwipeDoneHasNewerActivity(swiped, current)) {
        return false
    }
    val shown = swiped.latestActivitySeq?.takeIf(::isCanonicalPositiveActivitySeq) ?: return false
    if (!swiped.doneFrontierSeqPresent || swiped.doneFrontierSeq != shown || swiped.readStateLatestActivitySeq != shown) {
        return false
    }
    val latestSenderKind =
        if (current.kind == InboxItemKind.Thread) current.latestActivitySenderKind else current.lastMessageSenderKind
    if (latestSenderKind != MemberKind.System) return false
    if (current.hasMention) return false
    val swipedWaitingSince = if (swiped.kind == InboxItemKind.Thread) swiped.taskWaiting?.since else null
    val currentWaiting = if (current.kind == InboxItemKind.Thread) current.taskWaiting else null
    if (currentWaiting != null && currentWaiting.since != swipedWaitingSince) return false
    return true
}

/**
 * Evaluates a waiting Done against [current] (parity with web `swipeDoneCommitItem` / `#proj-o11y:#53`):
 * - No longer listed: still commits [swiped] (store decides from what it holds).
 * - Newer activity: calls off with [ActivityReappearCause.CalloffNewerActivity].
 * - Same seqs and frontier: commits [current] with `frontierCaughtUp = false`.
 * - Non-joint row whose `doneFrontierSeq` alone caught up to `<= swiped.latestActivitySeq` (with
 *   `readStateLatestActivitySeq` absent or `<= swiped.latestActivitySeq`): commits [current] with
 *   `frontierCaughtUp = true`.
 * - Any other frontier or seq change (frontier past shown seq, joint row, seq regression): calls off
 *   with [ActivityReappearCause.CalloffFrontierMoved].
 */
internal fun evaluateActivitySwipeDone(swiped: InboxItem, current: InboxItem?): ActivitySwipeDoneDecision {
    if (current == null) return ActivitySwipeDoneDecision.Commit(swiped, frontierCaughtUp = false)
    if (
        current.kind == InboxItemKind.MentionAction ||
        swiped.kind == InboxItemKind.MentionAction ||
        current.kind == InboxItemKind.System ||
        swiped.kind == InboxItemKind.System
    ) {
        return ActivitySwipeDoneDecision.Commit(current, frontierCaughtUp = false)
    }
    if (current.kind == InboxItemKind.Object || swiped.kind == InboxItemKind.Object) {
        return if (
            current.kind == InboxItemKind.Object &&
            swiped.kind == InboxItemKind.Object &&
            current.activityObject?.doneFrontierSeq == swiped.activityObject?.doneFrontierSeq
        ) {
            ActivitySwipeDoneDecision.Commit(current, frontierCaughtUp = false)
        } else {
            ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffFrontierMoved, ActivitySeqChange.None)
        }
    }
    val seqChange = activitySwipeDoneSeqChange(swiped, current)
    if (activitySwipeDoneHasNewerActivity(swiped, current)) {
        return ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffNewerActivity, seqChange)
    }
    val requestFrontierChanged = current.activityDoneRequestFrontier() != swiped.activityDoneRequestFrontier()
    if (seqChange == ActivitySeqChange.None && !requestFrontierChanged) {
        return ActivitySwipeDoneDecision.Commit(current, frontierCaughtUp = false)
    }
    val swipedSeq = swiped.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
    val servedFrontier = current.doneFrontierSeq?.takeIf(::isCanonicalPositiveActivitySeq)
    val servedReadMarker = current.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
    val caughtUp =
        seqChange == ActivitySeqChange.Frontier &&
            !current.isJointActivityRow() &&
            !swiped.isJointActivityRow() &&
            swipedSeq != null &&
            servedFrontier != null &&
            compareActivitySeq(servedFrontier, swipedSeq) <= 0 &&
            (servedReadMarker == null || compareActivitySeq(servedReadMarker, swipedSeq) <= 0)
    return if (caughtUp) {
        ActivitySwipeDoneDecision.Commit(current, frontierCaughtUp = true)
    } else {
        ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffFrontierMoved, seqChange)
    }
}

/**
 * The intent to send when [pending] commits, or null to write nothing. [current] is the row as the list
 * presents it now (null: no longer presented). A Done follows [evaluateActivitySwipeDone]. An Unfollow
 * always goes out: the person stops following whatever the thread says next (raft-design #790); it names
 * its list owner so the store writes it even if that list has since moved to another filter.
 */
internal fun activitySwipeDeferredCommitIntent(
    pending: ActivityPendingSwipeDone,
    current: InboxItem?,
    trigger: ActivityDoneCommitTrigger = ActivityDoneCommitTrigger.ToastClosed,
    nowMillis: Long = pending.clickedAtMillis,
): SharedActivityIntent? =
    when (pending.action) {
        ActivitySwipeDeferredAction.Done ->
            if (trigger == ActivityDoneCommitTrigger.SystemLine) {
                SharedActivityIntent.MarkDone(
                    item = pending.item,
                    listOwnerUserId = pending.listOwnerUserId,
                    listOwnerServerId = pending.listOwnerServerId,
                    commitTrigger = trigger,
                    waitMs = (nowMillis - pending.clickedAtMillis).coerceAtLeast(0L),
                    wasUnreadAtClick = pending.wasUnreadAtClick,
                    frontierCaughtUp = false,
                    asPressed = true,
                )
            } else {
                (evaluateActivitySwipeDone(pending.item, current) as? ActivitySwipeDoneDecision.Commit)?.let { decision ->
                    SharedActivityIntent.MarkDone(
                        item = decision.item,
                        listOwnerUserId = pending.listOwnerUserId,
                        listOwnerServerId = pending.listOwnerServerId,
                        commitTrigger = trigger,
                        waitMs = (nowMillis - pending.clickedAtMillis).coerceAtLeast(0L),
                        wasUnreadAtClick = pending.wasUnreadAtClick,
                        frontierCaughtUp = decision.frontierCaughtUp,
                    )
                }
            }
        ActivitySwipeDeferredAction.Unfollow ->
            SharedActivityIntent.UnfollowThread(
                item = current?.takeIf { it.isFollowedActivityThread } ?: pending.item,
                listOwnerUserId = pending.listOwnerUserId,
                listOwnerServerId = pending.listOwnerServerId,
            )
    }

/**
 * The row to send MarkDone for when a swiped Done commits. The person swiped what they saw; if the row has
 * moved on since (newer activity or an un-catchable frontier move), nothing is written and the row simply
 * comes back with its news. A row no longer presented is still sent: the store decides from what it holds.
 */
internal fun activitySwipeDoneCommitItem(swiped: InboxItem, current: InboxItem?): InboxItem? =
    (evaluateActivitySwipeDone(swiped, current) as? ActivitySwipeDoneDecision.Commit)?.item

/** An Unfollow / Mute (already applied) whose toast offers Undo. */
@Immutable
internal data class ActivityPendingSwipeEnd(val item: InboxItem, val action: ActivitySwipeEndAction, val token: Long)

/** One step of [ActivitySwipeEndUndoState]: the next state, and the swipe to reverse now, if any. */
internal data class ActivitySwipeEndTransition(val state: ActivitySwipeEndUndoState, val reverse: ActivityPendingSwipeEnd?)

/**
 * The toast of the latest Mute (an Unfollow waits for its toast instead: [ActivitySwipeDoneUndoState]). The
 * action is written on tap, so a newer action, the window running out or the list owner going away only
 * drops the toast; Undo returns the swipe to reverse.
 * Pure; unit-tested.
 */
@Immutable
internal data class ActivitySwipeEndUndoState(
    val pending: ActivityPendingSwipeEnd? = null,
    private val nextToken: Long = 1L,
) {
    fun swipe(item: InboxItem, action: ActivitySwipeEndAction): ActivitySwipeEndUndoState =
        ActivitySwipeEndUndoState(ActivityPendingSwipeEnd(item, action, nextToken), nextToken + 1)

    /** Undo of [token]'s toast: reverse it. A stale toast's token does nothing. */
    fun undo(token: Long): ActivitySwipeEndTransition {
        val undone = pending?.takeIf { it.token == token } ?: return ActivitySwipeEndTransition(this, reverse = null)
        return ActivitySwipeEndTransition(copy(pending = null), undone)
    }

    /** The undo window of [token] ran out: the swipe stands. */
    fun expire(token: Long): ActivitySwipeEndUndoState = if (pending?.token == token) copy(pending = null) else this

    /** Another swipe's toast takes over, or the list owner goes away: the swipe stands. */
    fun dismiss(): ActivitySwipeEndUndoState = if (pending == null) this else copy(pending = null)
}

/** Whether tapping [action] on the end swipe layer removes the row from the list (Mute keeps it). */
internal fun activitySwipeEndActionRemovesRow(action: ActivitySwipeEndAction): Boolean =
    when (action) {
        ActivitySwipeEndAction.UnfollowThread -> true
        ActivitySwipeEndAction.MuteActivity -> false
    }

/**
 * Whether a non-swipe row action (row Done button, long-press menu, screen reader) immediately
 * removes the row from the list (`unfollow-object` keeps the row listed until its Undo toast ends).
 */
internal fun activityRowActionRemovesRow(actionId: String): Boolean =
    actionId == "done" || actionId == "unfollow-thread"


/**
 * Panel-level holder for the Activity list's open swipe row and its hit-test geometry, hoisted
 * above Header / FilterBar so outside taps anywhere on the Activity panel dismiss an open row and
 * tab switches (`active = false`) close it cleanly.
 */
@Stable
internal class ActivitySwipeListHostState {
    var openRow by mutableStateOf(ActivitySwipeOpenRow())
    val geometry = ActivitySwipeOpenRowGeometry()
    internal var beforeFilterChangeFlush: (() -> Unit)? = null

    fun updateOpenRow(next: ActivitySwipeOpenRow) {
        if (next != openRow) openRow = next
        if (next.key == null) geometry.clearOpenRow()
    }

    fun close() {
        updateOpenRow(openRow.close())
    }

    fun flushBeforeFilterChange() {
        beforeFilterChangeFlush?.invoke()
    }
}

/** Whether an in-flight row exit is driven by non-swipe collapse (`exiting = true`) or directly by a swipe gesture. */
internal enum class ActivityRowExitMode {
    Collapse,
    Swipe,
}

/** One row removal captured at gesture-commit time and waiting for its exit animation before committing. */
@Immutable
internal data class ActivityPendingRowExit(
    val item: InboxItem,
    val actionId: String,
    val mode: ActivityRowExitMode = ActivityRowExitMode.Collapse,
    val ownerIdentity: String? = null,
    val listOwnerUserId: String? = null,
    val listOwnerServerId: String? = null,
    val clickedAtMillis: Long? = null,
    /** Captured companion Artifacts for Done exits so pinned-row exit animations never drop them. */
    val companionArtifacts: List<InboxItem> = emptyList(),
)

/**
 * Unified list-level tracker for rows currently animating out (both swipe Done / swipe Unfollow
 * and non-swipe row Done button / long-press menu / screen-reader removals). Captures the live
 * [InboxItem] and list owner at gesture-commit time so mid-animation scroll-off, row disposal,
 * list-key mutations, or filter/server switches commit each removal exactly once without dropping
 * or double-committing it. Pure; unit-tested.
 */
@Immutable
internal data class ActivityRowExitState(
    val exitingByKey: Map<String, ActivityPendingRowExit> = emptyMap(),
) {
    /** True while any exit (non-swipe collapse or swipe-driven exit) is in flight for [key]. */
    fun isExiting(key: String): Boolean = key in exitingByKey

    /**
     * True when a non-swipe removal should drive [ActivitySwipeActionsBox]'s `exiting` collapse.
     * Swipe-driven exits run their own slide/collapse inside the row controller directly.
     */
    fun isCollapseExiting(key: String, ownerIdentity: String? = null): Boolean {
        val pending = exitingByKey[key] ?: return false
        if (pending.mode != ActivityRowExitMode.Collapse) return false
        return ownerIdentity == null || pending.ownerIdentity == null || pending.ownerIdentity == ownerIdentity
    }

    /** Companion Artifact keys currently hidden alongside an exiting Done row. */
    fun exitingCompanionKeys(): Set<String> {
        if (exitingByKey.isEmpty()) return emptySet()
        return buildSet {
            exitingByKey.values.forEach { pending ->
                pending.companionArtifacts.forEach { add(it.key) }
            }
        }
    }

    fun start(
        item: InboxItem,
        actionId: String,
        mode: ActivityRowExitMode = ActivityRowExitMode.Collapse,
        ownerIdentity: String? = null,
        listOwnerUserId: String? = null,
        listOwnerServerId: String? = null,
        clickedAtMillis: Long? = null,
        companionArtifacts: List<InboxItem> = emptyList(),
    ): ActivityRowExitState =
        if (item.key in exitingByKey) {
            this
        } else {
            copy(
                exitingByKey =
                    exitingByKey +
                        (item.key to
                            ActivityPendingRowExit(
                                item = item,
                                actionId = actionId,
                                mode = mode,
                                ownerIdentity = ownerIdentity,
                                listOwnerUserId = listOwnerUserId,
                                listOwnerServerId = listOwnerServerId,
                                clickedAtMillis = clickedAtMillis,
                                companionArtifacts = companionArtifacts,
                            )),
            )
        }

    fun complete(key: String): Pair<ActivityRowExitState, ActivityPendingRowExit?> {
        val pending = exitingByKey[key] ?: return this to null
        return copy(exitingByKey = exitingByKey - key) to pending
    }

    /**
     * Partitions exits when the rendered list keys change: entries still in [listedKeys] keep
     * animating; entries dropped from [listedKeys] are popped and returned so the caller commits
     * them instead of silently discarding them.
     */
    fun retainOrCommitDropped(listedKeys: Collection<String>): Pair<ActivityRowExitState, List<ActivityPendingRowExit>> {
        if (exitingByKey.isEmpty()) return this to emptyList()
        val listedSet = listedKeys as? Set<String> ?: listedKeys.toSet()
        val dropped = mutableListOf<ActivityPendingRowExit>()
        val retained = LinkedHashMap<String, ActivityPendingRowExit>(exitingByKey.size)
        for ((key, pending) in exitingByKey) {
            if (key in listedSet) {
                retained[key] = pending
            } else {
                dropped += pending
            }
        }
        if (dropped.isEmpty()) return this to emptyList()
        return copy(exitingByKey = retained) to dropped
    }

    fun flushAll(): Pair<ActivityRowExitState, List<ActivityPendingRowExit>> =
        if (exitingByKey.isEmpty()) this to emptyList() else ActivityRowExitState() to exitingByKey.values.toList()
}

/**
 * Closes the list's open row on a pointer going down outside it ([ActivitySwipeOpenRow.onPointerDown]); a
 * tap that closes it is swallowed, so it does not also open a conversation or trigger a header action.
 * Put it on the panel container covering Header, FilterBar, and list, after [ActivitySwipeOpenRowGeometry.trackPanel].
 */
internal fun Modifier.activitySwipeCloseOnOutsideDown(
    geometry: ActivitySwipeOpenRowGeometry,
    openRow: () -> ActivitySwipeOpenRow,
    onChange: (ActivitySwipeOpenRow) -> Unit,
): Modifier =
    pointerInput(geometry) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val current = openRow()
            if (current.key == null) return@awaitEachGesture
            val next = current.onPointerDown(insideOpenRow = geometry.containsInOpenRow(down.position, expectedKey = current.key))
            if (next == current) return@awaitEachGesture
            onChange(next)
            raftSwipeRowSwallowTap(down.id, down.position)
        }
    }

/**
 * Where the open row is, for [activitySwipeCloseOnOutsideDown]: the panel container and the open
 * row's layout coordinates, read at DOWN time only (not snapshot state).
 */
internal class ActivitySwipeOpenRowGeometry {
    private var panel: LayoutCoordinates? = null
    private var openRowKey: String? = null
    private var openRow: LayoutCoordinates? = null

    fun trackPanel(modifier: Modifier): Modifier = modifier.onPlaced { panel = it }

    fun onOpenRowPlaced(coordinates: LayoutCoordinates) {
        onOpenRowPlaced(rowKey = null, coordinates = coordinates)
    }

    fun onOpenRowPlaced(rowKey: String?, coordinates: LayoutCoordinates) {
        openRowKey = rowKey
        openRow = coordinates
    }

    fun clearOpenRow() {
        openRowKey = null
        openRow = null
    }

    fun containsInOpenRow(position: Offset, expectedKey: String? = null): Boolean {
        if (expectedKey != null && openRowKey != null && openRowKey != expectedKey) return false
        val panelCoordinates = panel?.takeIf { it.isAttached } ?: return false
        val rowCoordinates = openRow?.takeIf { it.isAttached } ?: return false
        // Clip to ancestor viewport bounds so a row partially scrolled behind the Header / FilterBar
        // does not swallow outside taps meant to dismiss it.
        return panelCoordinates.localBoundingBoxOf(rowCoordinates, clipBounds = true).contains(position)
    }
}


/**
 * Hosts one conversation-list row with its swipe buttons: [buttons] at its end (a swipe toward the start)
 * and [startButton] at its start (a swipe toward the end). Neither (and not [exiting]): no swipe, the row
 * renders as is. [openSide] is the side the list has this row open on ([ActivitySwipeOpenRow]), null when
 * closed; the row reports a claimed swipe, and how it settles, through [onOpenChange]. [onDone] applies
 * Done (8 s Undo); [onAction] Unfollow or Mute; [onToggleRead] the start button's Mark as read / unread.
 * [gestureKey] resets an active pre-commit drag when the list's order generation changes; [stateKey] owns
 * the reveal / exit controller so unrelated list reorders do not abort an in-progress Done exit animation.
 * [exiting] / [onExitCollapsed] drive a height-collapse exit for non-swipe removals (row button / menu);
 * [onBeforeDone] / [onBeforeExitAction] run synchronously at gesture-commit time to capture the live row
 * before the exit animation begins; [onInFlightExitDisposed] flushes any uncommitted exit if this row
 * leaves composition mid-animation. [previewRevealFraction] slides the row by that share of its width on
 * top of [openSide] (negative: toward the end), for screenshots only.
 */
@Composable
internal fun ActivitySwipeActionsBox(
    gestureKey: String,
    buttons: List<ActivitySwipeButton>,
    openSide: ActivitySwipeSide?,
    onOpenChange: (ActivitySwipeSide?) -> Unit,
    onDone: () -> Unit,
    onAction: (ActivitySwipeEndAction) -> Unit,
    modifier: Modifier = Modifier,
    startButton: ActivitySwipeButton? = null,
    onToggleRead: () -> Unit = {},
    onOpenRowPlaced: ((LayoutCoordinates) -> Unit)? = null,
    stateKey: String = gestureKey,
    exiting: Boolean = false,
    onExitCollapsed: () -> Unit = {},
    onBeforeDone: () -> Boolean = { true },
    onBeforeExitAction: (ActivitySwipeEndAction) -> Boolean = { true },
    onInFlightExitDisposed: () -> Unit = {},
    previewRevealFraction: Float = 0f,
    content: @Composable () -> Unit,
) {
    val trailingActions = buttons.map { rememberActivitySwipeAction(it) }
    val leadingAction = startButton?.let { rememberActivitySwipeAction(it) }
    RaftSwipeRow(
        gestureKey = gestureKey,
        trailingActions = trailingActions,
        openSide = openSide,
        onOpenChange = onOpenChange,
        rowColor = RaftColor.SurfaceWhite,
        modifier = modifier,
        // Done is always the outer button when the row has it (activitySwipeButtons).
        fullSwipe = ActivitySwipeButton.Done in buttons,
        onFullSwipe = onDone,
        onTrailingAction = { action -> action.activitySwipeEndAction?.let(onAction) },
        removesRow = { action -> action.activitySwipeEndAction?.let(::activitySwipeEndActionRemovesRow) ?: false },
        leadingAction = leadingAction,
        onLeadingAction = onToggleRead,
        onOpenRowPlaced = onOpenRowPlaced,
        stateKey = stateKey,
        exiting = exiting,
        onExitCollapsed = onExitCollapsed,
        onBeforeFullSwipe = onBeforeDone,
        onBeforeRemovingAction = { action -> action.activitySwipeEndAction?.let(onBeforeExitAction) ?: true },
        onInFlightExitDisposed = onInFlightExitDisposed,
        previewRevealFraction = previewRevealFraction,
        content = content,
    )
}

/** The Unfollow or Mute behind a [RaftSwipeAction] made by [rememberActivitySwipeAction] (null: Done, Read, Unread). */
private val RaftSwipeAction.activitySwipeEndAction: ActivitySwipeEndAction?
    get() = ActivitySwipeButton.entries.firstOrNull { it.name == key }?.endAction

/**
 * [button] as the design system's swipe cell (mock v1, #785): Done solid `success` with ink in both themes
 * (dark mode is still solid green with ink); the others `fill-muted` with `foreground`. Each uses its
 * action's menu icon, as on web.
 */
@Composable
private fun rememberActivitySwipeAction(button: ActivitySwipeButton): RaftSwipeAction {
    val colors = RaftTheme.colors
    val solid = button == ActivitySwipeButton.Done
    val background = if (solid) RaftUiPalette.success else colors.fillMuted
    val foreground = if (solid) RaftColor.StickerInk else colors.foreground
    val testLabels = LocalActivitySwipeButtonTestLabels.current
    val label =
        when {
            testLabels != null -> testLabels(button)
            else ->
                when (button) {
                    ActivitySwipeButton.Done -> stringResource(Res.string.activity_swipe_layer_done)
                    ActivitySwipeButton.Unfollow -> stringResource(Res.string.activity_swipe_layer_unfollow)
                    ActivitySwipeButton.Mute -> stringResource(Res.string.activity_swipe_layer_mute)
                    ActivitySwipeButton.Read -> stringResource(Res.string.activity_swipe_layer_read)
                    ActivitySwipeButton.Unread -> stringResource(Res.string.activity_swipe_layer_unread)
                }
        }
    return remember(button, label, background, foreground) {
        RaftSwipeAction(
            key = button.name,
            label = label,
            background = background,
            foreground = foreground,
            icon = { tint -> ActivitySwipeButtonIcon(button, tint) },
        )
    }
}

@Composable
private fun ActivitySwipeButtonIcon(button: ActivitySwipeButton, tint: Color) {
    when (button) {
        ActivitySwipeButton.Done -> RaftGlyphIcon(RaftGlyph.Check, size = 18.dp, color = tint)
        // Unfollow thread is UnfollowThreadIcon, as on web.
        ActivitySwipeButton.Unfollow ->
            RaftLucideIcon(RaftLucideIconName.UnfollowThread, Modifier.size(18.dp), color = raftArgbHex(tint))
        ActivitySwipeButton.Mute ->
            RaftLucideIcon(RaftLucideIconName.BellOff, Modifier.size(18.dp), color = raftArgbHex(tint))
        // Mark as read / unread (web InboxContextMenu): message-square-check / message-square-dot.
        ActivitySwipeButton.Read ->
            RaftLucideIcon(RaftLucideIconName.MessageSquareCheck, Modifier.size(18.dp), color = raftArgbHex(tint))
        ActivitySwipeButton.Unread ->
            RaftLucideIcon(RaftLucideIconName.MessageSquareDot, Modifier.size(18.dp), color = raftArgbHex(tint))
    }
}
