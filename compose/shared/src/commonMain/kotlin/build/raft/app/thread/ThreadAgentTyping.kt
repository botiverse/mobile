package build.raft.app.thread

import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.resources.*
import build.raft.app.toRaftAvatarLabel
import build.raft.app.workingNowFaces
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.EmptyRaftAgentStatusResolver
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.RaftColor
import build.raft.app.RaftLiveRootAnchorRef
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.RaftPopoverAnchorResolver
import build.raft.app.RaftPopoverLocalPoint
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.RaftWorkingFaces
import build.raft.app.RaftWorkingNowPopover
import build.raft.app.RaftWorkingNowSource
import build.raft.app.rememberRaftWorkingNowTurnSource
import build.raft.app.compat.ui.collectAsStateWhileStarted
import build.raft.app.data.AgentTypingSentenceTemplates
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.RaftLiveAgentActivityItem
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.formatAgentTypingSentence
import build.raft.app.data.typingAgentIds
import build.raft.app.fill
import build.raft.app.model.AgentStatus
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.parseConversationKindOrNull
import build.raft.app.raftCaptureLiveRootAnchor
import build.raft.app.resolveCurrentPlacement
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.components.collectIsHoveredAsStateDirect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Agent typing line (raft-design 0042, `working-agents.md` "Who is about to post"; web
 * `components/message/AgentTypingLine.tsx`): up to three still 19dp faces and one muted sentence,
 * floating over the bottom of the conversation just above the composer. Agents only. Nothing moves:
 * no dots, no shimmer, no entrance.
 */

/** One agent about to post here, named from the directory. */
@Immutable
internal data class ThreadTypingAgent(
    val agentId: String,
    val name: String,
    /** The face the page already knows for the agent; [RaftMemberAvatar] still reads the directory first. */
    val avatarWireValue: String?,
)

/**
 * The page's line above the composer: who is typing ([agents], in the order they started) and, in a
 * channel, who of its agents is working ([working], in the order they started). Never both empty.
 *
 * [workingNow] is set in a channel only (not a DM, a Lounge or a thread; web `workingAgentIdKey`):
 * there the line says who is working here, typing included, and opens Working now. Elsewhere the
 * line is today's typing line.
 */
@Immutable
internal data class ThreadAgentTypingUi(
    val serverId: String,
    val agents: List<ThreadTypingAgent>,
    val working: List<RaftLiveAgentActivityItem> = emptyList(),
    val workingNow: RaftWorkingNowSource? = null,
)

/** What the line's sentence says (web AgentTypingLine, #13551). */
internal sealed interface ThreadWorkingLineSentence {
    /** The typing sentence alone: outside a channel, or everyone working here is typing. */
    data object Typing : ThreadWorkingLineSentence

    /** Nobody types: "3 agents working here". */
    data class WorkingHere(val count: Int) : ThreadWorkingLineSentence

    /** "Kirby is typing… · 2 others working": [others] work here and are not typing. */
    data class TypingAndOthers(val others: Int) : ThreadWorkingLineSentence
}

/**
 * The line in a channel (web AgentTypingLine with `workingAgentIdKey`): [faces] are the working
 * agents in the order they started, never reordered by typing, then any typer not reported working
 * (the stack draws the first [RaftWorkingNowMaxFaces]); Working now lists the same [faces], where an
 * agent in [typingIds] reads "Typing…".
 */
@Immutable
internal data class ThreadWorkingLine(
    val faces: List<RaftLiveAgentActivityItem>,
    val typingIds: Set<String>,
    val sentence: ThreadWorkingLineSentence,
)

/** Typing is one kind of working (stdrc, web #13551): how typing and working combine on the line. */
internal fun threadWorkingLine(typing: List<ThreadTypingAgent>, working: List<RaftLiveAgentActivityItem>): ThreadWorkingLine {
    val typingIds = typing.mapTo(LinkedHashSet()) { it.agentId }
    val workingIds = working.mapTo(HashSet()) { it.agentId }
    val faces = working + typing.filter { it.agentId !in workingIds }.map { it.toWorkingNowRow() }
    val others = working.count { it.agentId !in typingIds }
    val sentence =
        when {
            typing.isNotEmpty() && others == 0 -> ThreadWorkingLineSentence.Typing
            typing.isEmpty() -> ThreadWorkingLineSentence.WorkingHere(faces.size)
            else -> ThreadWorkingLineSentence.TypingAndOthers(others)
        }
    return ThreadWorkingLine(faces, typingIds, sentence)
}

/** Working now's row for an agent about to post that live activity has not reported working (web `typerRow`). */
private fun ThreadTypingAgent.toWorkingNowRow(): RaftLiveAgentActivityItem =
    RaftLiveAgentActivityItem(agentId = agentId, name = name, avatarWireValue = avatarWireValue, status = AgentStatus.Working, startedAt = 0L)

/** The sentence [line] says: [typingSentence] (web `formatAgentTypingSentence`) and the two working templates. */
internal fun formatThreadWorkingLineSentence(
    line: ThreadWorkingLine,
    typingSentence: String,
    workingHere: (count: Int) -> String,
    typingAndOthers: (typing: String, others: Int) -> String,
): String =
    when (val sentence = line.sentence) {
        ThreadWorkingLineSentence.Typing -> typingSentence
        is ThreadWorkingLineSentence.WorkingHere -> workingHere(sentence.count)
        is ThreadWorkingLineSentence.TypingAndOthers -> typingAndOthers(typingSentence, sentence.others)
    }

/**
 * The agents of a channel's roster that live activity lists as working themselves (never agents
 * busy only through their Workers — a Worker's channel is not known, botiverse/slock #16819), in
 * the order they started.
 */
internal fun List<RaftLiveAgentActivityItem>.workingAmong(agentIds: Set<String>): List<RaftLiveAgentActivityItem> =
    if (agentIds.isEmpty()) {
        emptyList()
    } else {
        filter {
            it.agentId in agentIds &&
                (it.status == build.raft.app.model.AgentStatus.Working || it.status == build.raft.app.model.AgentStatus.Thinking)
        }
    }

/**
 * Whether the page is a channel whose line says who works there (web ChatPanel `workingAgentIdKey`:
 * not a DM, a thread or a Lounge). A task conversation renders on the channel surface but is a
 * sub-conversation the web shows in its ThreadPanel, which never says who works there: only who types.
 */
internal fun RaftThreadScreenPayload.showsChannelWorkingLine(isLounge: Boolean): Boolean =
    surfaceKind == RaftThreadSurfaceKind.Channel && !isLounge &&
        parseConversationKindOrNull(channelKind) !in NoChannelWorkingLineKinds

private val NoChannelWorkingLineKinds =
    setOf(ConversationKind.Task, ConversationKind.Thread, ConversationKind.DirectMessage)

internal val LocalThreadAgentTyping = compositionLocalOf<ThreadAgentTypingUi?> { null }

/**
 * Whether this conversation can ever show the typing / working line: only where it has a composer
 * to sit on (web renders the line with the composer only). Not for a channel previewed without
 * joining (the join footer) or an archived one (the archived banner).
 *
 * The condition for the line itself ([rememberThreadAgentTyping]); the list's end makes room for
 * the line exactly while it shows ([threadBottomSpacerAndAnchorTrailingHeight]), so nothing is
 * reserved here while nobody types or works. Read from the conversation's own flags only, never
 * from access resolution or write authority, which change while a conversation is open.
 */
internal fun RaftThreadScreenPayload.agentTypingLineCanShow(): Boolean = showComposer && joined && !channelArchived

/**
 * The conversation an `agent:typing` names for this page: a reply thread is its parent channel and
 * root message (web ThreadPanel `typingChannelId` + `parentMessageId`); a channel or DM is itself.
 */
internal fun RaftThreadScreenPayload.agentTypingConversation(): Pair<String, String?>? {
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
        val channel = parentChannelId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val root = parentMessageId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return channel to root
    }
    val channel =
        streamChannelId?.trim()?.takeIf { it.isNotBlank() }
            ?: sourceThreadId?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
    return channel to null
}

/**
 * Names the typing agents. Only agents: an id the directory knows as anyone else is dropped. An id
 * it doesn't know yet still shows, as [fallbackName] (web `activity.live.agentFallback`).
 *
 * Faces resolve like message rows ([raftMemberAvatarResolver]): a server member's rendered avatar
 * (pixel face or image), else [durableAvatar], the last avatar persisted for the id while the
 * directory has none.
 */
internal fun resolveThreadTypingAgents(
    agentIds: List<String>,
    serverMembers: List<MemberProfile>,
    channelMembers: List<RaftThreadMemberItem>,
    fallbackName: String,
    durableAvatar: (String) -> String? = { null },
): List<ThreadTypingAgent> =
    agentIds.mapNotNull { id ->
        val server = serverMembers.firstOrNull { it.id.value == id }
        if (server != null) {
            if (server.kind != MemberKind.Agent) return@mapNotNull null
            val name = server.displayName.ifBlank { server.handle }.ifBlank { fallbackName }
            return@mapNotNull ThreadTypingAgent(id, name, server.avatarWireValueForRenderedAvatar() ?: durableAvatar(id))
        }
        val channel = channelMembers.firstOrNull { it.id == id }
        if (channel != null) {
            if (!channel.kind.equals("agent", ignoreCase = true)) return@mapNotNull null
            val name = channel.displayName.ifBlank { channel.handle }.ifBlank { fallbackName }
            return@mapNotNull ThreadTypingAgent(id, name, channel.avatarUrl?.takeIf { it.isNotBlank() } ?: durableAvatar(id))
        }
        ThreadTypingAgent(id, fallbackName, durableAvatar(id))
    }

internal fun SharedServerChannelMembersSlice?.matchingChannelOrNull(
    serverId: String,
    channelId: String,
): SharedServerChannelMembersSlice? =
    this?.takeIf { it.serverId == serverId && it.channelId == channelId }

/**
 * Channel agent IDs allowed into the bottom "Working now" line.
 *
 * Uses [cachedChannelMembers] when [cachedChannelMembersAuthoritative] is true (live channel slice
 * from [SharedServerMembersStore], including realtime additions/removals). Otherwise prefers
 * hydrated [payloadMembers], falling back to non-authoritative per-channel [cachedChannelMembers]
 * (e.g. a durable stand-in or in-flight slice) on initial frames before background member
 * hydration lands so an active channel agent does not pop the 30dp working-line slot post-open.
 */
internal fun resolveThreadWorkingChannelAgentIds(
    payloadMembers: List<RaftThreadMemberItem>,
    cachedChannelMembers: List<MemberProfile>,
    cachedChannelMembersAuthoritative: Boolean = false,
): Set<String> {
    if (cachedChannelMembersAuthoritative) {
        if (cachedChannelMembers.isEmpty()) return emptySet()
        return cachedChannelMembers.asSequence()
            .filter { it.kind == MemberKind.Agent }
            .mapNotNull { it.id.value.trim().takeIf(String::isNotEmpty) }
            .toHashSet()
    }
    if (payloadMembers.isNotEmpty()) {
        return payloadMembers.asSequence()
            .filter { it.kind.equals("agent", ignoreCase = true) }
            .mapNotNull { it.id.trim().takeIf(String::isNotEmpty) }
            .toHashSet()
    }
    if (cachedChannelMembers.isEmpty()) return emptySet()
    return cachedChannelMembers.asSequence()
        .filter { it.kind == MemberKind.Agent }
        .mapNotNull { it.id.value.trim().takeIf(String::isNotEmpty) }
        .toHashSet()
}

/**
 * Binds the page to the shell's agent typing store: the page's server is the store's (a switch
 * starts over), and the line lists who is about to post into this page's conversation. In a
 * channel ([RaftThreadScreenPayload.showsChannelWorkingLine]) it also lists the channel's agents
 * that live activity has at work ([SharedLiveAgentActivityStore], fed by `agent:activity` and
 * `agent:activity_state`), while Settings › Appearance › Live agent activity is on (web
 * `showLiveAgentActivityBar`), and [openAgent] is where a Working now row goes. Null while nobody
 * types or works here, or while the page shows no composer (web renders the line with the composer
 * only).
 */
@Composable
internal fun rememberThreadAgentTyping(
    payload: RaftThreadScreenPayload,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    serverMembersStore: SharedServerMembersStore?,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    openAgent: (agentId: String) -> Unit = {},
): ThreadAgentTypingUi? {
    val store = remember(sharedStores, storeScope) { sharedStores.agentTypingStore(storeScope) }
    val server = serverId?.trim()?.takeIf { it.isNotBlank() }
    LaunchedEffect(store, server) { store.bindServer(server) }
    val conversation = payload.agentTypingConversation()
    val agentIds by
        key(store, server, conversation) {
            val initialAgentIds =
                remember {
                    store.state.value.typingAgentIds(server, conversation?.first, conversation?.second)
                }
            remember {
                if (server == null || conversation == null) {
                    flowOf(emptyList())
                } else {
                    store.state
                        .map { it.typingAgentIds(server, conversation.first, conversation.second) }
                        .distinctUntilChanged()
                }
            }.collectAsState(initialAgentIds)
        }
    // A channel's agents at work (web useChannelWorkingAgents), with the Live agent activity setting.
    val lounges by RaftAgentLounges.lounges.collectAsState()
    val inChannel =
        server != null && conversation != null &&
            payload.showsChannelWorkingLine(isLounge = lounges[server]?.containsKey(conversation.first) == true)
    val showLiveAgentActivity = RaftDisplayPreferenceRuntime.observeShowLiveAgentActivity()
    val workingSource =
        if (inChannel && server != null && showLiveAgentActivity) {
            remember(sharedStores, storeScope, server) { sharedStores.liveAgentActivity(storeScope).itemsFlow(server) }
        } else {
            null
        }
    val liveItems = workingSource?.collectAsState()?.value.orEmpty()
    val working =
        if (liveItems.isEmpty()) {
            emptyList()
        } else {
            val channelMembersSlice: SharedServerChannelMembersSlice? =
                if (inChannel && server != null && conversation != null && showLiveAgentActivity && serverMembersStore != null) {
                    val serverKey = remember(server) { ServerId(server) }
                    val trimmedChannelId = conversation.first.trim()
                    val channelKey = remember(trimmedChannelId) { ChannelId(trimmedChannelId) }
                    remember(serverMembersStore, serverKey, channelKey) {
                        serverMembersStore.channelMemberSliceFlow(serverKey, channelKey)
                    }.collectAsStateWhileStarted(
                        initial =
                            remember(serverMembersStore, serverKey, channelKey) {
                                serverMembersStore.currentChannelMemberSlice(serverKey, channelKey)
                            },
                    ).value.matchingChannelOrNull(serverId = serverKey.value, channelId = trimmedChannelId)
                } else {
                    null
                }
            val channelMembersAuthoritative =
                channelMembersSlice != null &&
                    channelMembersSlice.status == SharedServerMembersLoadStatus.Loaded &&
                    !channelMembersSlice.storedStandIn
            val channelAgentIds =
                remember(payload.members, channelMembersSlice?.members, channelMembersAuthoritative) {
                    resolveThreadWorkingChannelAgentIds(
                        payloadMembers = payload.members,
                        cachedChannelMembers = channelMembersSlice?.members.orEmpty(),
                        cachedChannelMembersAuthoritative = channelMembersAuthoritative,
                    )
                }
            remember(liveItems, channelAgentIds) { liveItems.workingAmong(channelAgentIds) }
        }
    val latestOpenAgent by rememberUpdatedState(openAgent)
    val workingNowTurnSource =
        if (inChannel && server != null) {
            rememberRaftWorkingNowTurnSource(sharedStores, storeScope, server)
        } else {
            null
        }
    val workingNow =
        if (inChannel && server != null) {
            remember(server, workingSource, agentStatusResolver, sharedStores, workingNowTurnSource) {
                RaftWorkingNowSource(
                    serverId = server,
                    items = workingSource ?: MutableStateFlow(emptyList()),
                    agentStatusResolver = agentStatusResolver,
                    subscriptions = sharedStores.agentActivitySubscriptions,
                    onOpenAgent = { agentId -> latestOpenAgent(agentId) },
                    turnSource = workingNowTurnSource,
                )
            }
        } else {
            null
        }
    if (server == null || (agentIds.isEmpty() && working.isEmpty()) || !payload.agentTypingLineCanShow()) return null
    val agents =
        if (agentIds.isEmpty()) {
            emptyList()
        } else {
            val membersState = serverMembersStore?.state?.collectAsState()?.value
            val serverMembers =
                remember(membersState, server) { serverMembersStore?.currentServerMembers(ServerId(server)).orEmpty() }
            val fallbackName = stringResource(Res.string.thread_agent_typing_agent_fallback)
            remember(agentIds, serverMembers, payload.members, payload.memberCandidates, fallbackName) {
                resolveThreadTypingAgents(agentIds, serverMembers, payload.members + payload.memberCandidates, fallbackName) { id ->
                    serverMembersStore?.durableMemberAvatarWireValue(ServerId(server), id)
                }
            }
        }
    if (agents.isEmpty() && working.isEmpty()) return null
    return remember(server, agents, working, workingNow) { ThreadAgentTypingUi(server, agents, working, workingNow) }
}

/** web `h-6`: the line's row. */
internal val ThreadAgentTypingLineHeight = 24.dp

/**
 * web `AgentTypingListEnd` `h-7.5`: the line's slot, added to the list's own end only while the line
 * shows ([threadBottomSpacerAndAnchorTrailingHeight]); nothing while nobody types or works here. It
 * is the line's row ([ThreadAgentTypingLineHeight]) and 6dp more, so the newest message rests whole
 * above the line, the list's own end between them.
 */
internal val ThreadAgentTypingListEndHeight = 30.dp

/**
 * Whether the line coming ([lineShown]) or going retires the viewport's intent to
 * [LazyViewportIntent.FollowingLatest] before the list's end changes height (web MessageTimeline
 * keeps a reader who follows the bottom pinned when AgentTypingListEnd appears or goes, and holds
 * the reading position of one scrolled up).
 *
 * The bottom-up list keeps a reader resting on its end there by itself: the rows ride up by the
 * slot, the newest message clear of the line, and come back when it goes. Only a reader there under
 * another intent (opened on the newest message from Inbox or Activity, a focused tail, a drag let go
 * just above the end) needs this; otherwise the reading anchor keeper puts the old position back
 * and the line covers the newest message's last line (Android 1.27.0, #proj-mobile #227). The
 * keyboard correction retires a parked tail the same way ([resolveThreadComposerInsetViewportAction]).
 *
 * When the line comes, any reader who sees the end row ([listEndInView]) sees the newest message
 * whole, and keeps seeing it whole above the line. When it goes, only a reader resting on the end
 * ([restsOnListEnd], the tolerance a settled drag counts as following) follows: one further up
 * keeps their place as far as the shorter end allows, where following would drop the rows by the
 * slot and then bring them back up to the end.
 *
 * Nothing to follow for a reader scrolled up (the end changes out of view), while a drag or fling
 * owns the viewport (a finger down included), before the placement settles (the initial anchor, a
 * share capture or an adaptive restore owns it), or while the loaded window stops short of the
 * latest messages ([newerPagePending]: newer pages decide where the end is).
 */
internal fun threadTypingLineEndFollowsLatest(
    reverseLayout: Boolean,
    lineShown: Boolean,
    intent: LazyViewportIntent,
    listEndInView: Boolean,
    restsOnListEnd: Boolean,
    scrollInProgress: Boolean,
    placementSettled: Boolean,
    newerPagePending: Boolean,
): Boolean =
    reverseLayout &&
        (if (lineShown) listEndInView else restsOnListEnd) &&
        !scrollInProgress &&
        placementSettled &&
        !newerPagePending &&
        intent != LazyViewportIntent.FollowingLatest &&
        intent != LazyViewportIntent.UserDragging

/**
 * Viewport reaction when the list's bottom clearance spacer changes height (Option A,
 * `dm:@artin:#234`):
 * - [None]: already following the bottom (the reversed list rides up/down natively in one frame),
 *   scrolled past the bottom spacer (`rawFirstVisibleItemIndex > 0`, 0 px movement natively), or
 *   another owner (user drag / initial placement) owns the viewport.
 * - [FollowLatest]: a reader parked at the list's end under another intent (opened focused on the
 *   newest message, or resting within tolerance) retires to [LazyViewportIntent.FollowingLatest]
 *   so the newest message rides clear above the overlay instead of being pulled back under it.
 * - [CompensateRawOffset]: a reader scrolled slightly up into history whose viewport still overlaps
 *   the bottom spacer (`rawFirstVisibleItemIndex == 0 && rawFirstVisibleItemScrollOffset > 0`)
 *   compensates its raw scroll offset by `+deltaPx` (clamped at 0) so every visible message stays
 *   stationary at 0 px movement even when the spacer grows or shrinks past the current offset.
 */
internal sealed interface ThreadBottomClearanceViewportAction {
    data object None : ThreadBottomClearanceViewportAction

    data object FollowLatest : ThreadBottomClearanceViewportAction

    data class CompensateRawOffset(val rawScrollOffset: Int) : ThreadBottomClearanceViewportAction
}

internal fun resolveThreadBottomClearanceViewportAction(
    reverseLayout: Boolean,
    prevOverlayShown: Boolean,
    nextOverlayShown: Boolean,
    prevSpacerHeightPx: Int,
    nextSpacerHeightPx: Int,
    intent: LazyViewportIntent,
    rawFirstVisibleItemIndex: Int,
    rawFirstVisibleItemScrollOffset: Int,
    rawFirstVisibleItemKey: Any?,
    listEndInView: Boolean,
    restsOnListEnd: Boolean,
    scrollInProgress: Boolean,
    placementSettled: Boolean,
    newerPagePending: Boolean,
): ThreadBottomClearanceViewportAction {
    val deltaPx = nextSpacerHeightPx - prevSpacerHeightPx
    if (!reverseLayout || deltaPx == 0 || scrollInProgress || !placementSettled) {
        return ThreadBottomClearanceViewportAction.None
    }
    if (intent == LazyViewportIntent.FollowingLatest || intent == LazyViewportIntent.UserDragging) {
        return ThreadBottomClearanceViewportAction.None
    }
    val idleToActive = !prevOverlayShown && nextOverlayShown && deltaPx > 0
    val shouldFollow =
        threadTypingLineEndFollowsLatest(
            reverseLayout = true,
            lineShown = idleToActive,
            intent = intent,
            listEndInView = listEndInView,
            restsOnListEnd = restsOnListEnd,
            scrollInProgress = false,
            placementSettled = true,
            newerPagePending = newerPagePending,
        )
    if (shouldFollow) {
        return ThreadBottomClearanceViewportAction.FollowLatest
    }
    if (
        rawFirstVisibleItemIndex == 0 &&
            rawFirstVisibleItemScrollOffset > 0 &&
            rawFirstVisibleItemKey == ThreadBottomScrollPaddingListItemKey
    ) {
        val compensated = (rawFirstVisibleItemScrollOffset + deltaPx).coerceAtLeast(0)
        if (compensated != rawFirstVisibleItemScrollOffset) {
            return ThreadBottomClearanceViewportAction.CompensateRawOffset(compensated)
        }
    }
    return ThreadBottomClearanceViewportAction.None
}

private const val ThreadAgentTypingMaxFaces = 3

@Composable
internal fun agentTypingSentenceTemplates(): AgentTypingSentenceTemplates =
    AgentTypingSentenceTemplates(
        one = stringResource(Res.string.thread_agent_typing_one),
        two = stringResource(Res.string.thread_agent_typing_two),
        three = stringResource(Res.string.thread_agent_typing_three),
        many = stringResource(Res.string.thread_agent_typing_many),
    )

/** raft-ui `MessageListEndFade` `h-timeline-section`: the list end fade, the section step. */
internal val ThreadMessageListEndFadeHeight = 24.dp

/**
 * The list's bottom edge over the composer (raft-ui `MessageListEndFade`, raft-design
 * `spacing.md` "Timeline rhythm"): always on, the panel color at the bottom to transparent upward
 * over the section step, so a message scrolled under the edge softens instead of being cut, and at
 * the end of the list it lies over the empty end. While the typing line shows, a solid strip of
 * panel color lies under the line and the fade above it stays inside the list's end
 * ([threadMessageListEndFadeGradientHeight]). The switch is instant, like the line itself. Under
 * the typing line and the jump controls; takes no pointer input and is hidden from accessibility.
 */
@Composable
internal fun ThreadMessageListEndFade(
    typingLineShown: Boolean,
    modifier: Modifier = Modifier,
    lineHeight: Dp = ThreadAgentTypingLineHeight,
) {
    val panel = RaftColor.Canvas
    Column(modifier = modifier.fillMaxWidth().clearAndSetSemantics {}) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(threadMessageListEndFadeGradientHeight(typingLineShown, lineHeight))
                .background(Brush.verticalGradient(listOf(panel.copy(alpha = 0f), panel))),
        )
        if (typingLineShown) {
            Box(Modifier.fillMaxWidth().height(lineHeight).background(panel))
        }
    }
}

/**
 * The fade's height above the solid strip: the section step while the typing line is hidden; while
 * it shows, the room the list's end leaves above the line (the end grown by the line's slot, minus
 * [lineHeight]), so the strip and its fade end where the newest message rests and
 * never cover its last line (artin 11-22). As on the web, the end grows while the line shows and a
 * fade about as tall as the hidden one runs above the strip.
 */
internal fun threadMessageListEndFadeGradientHeight(
    typingLineShown: Boolean,
    lineHeight: Dp = ThreadAgentTypingLineHeight,
): Dp =
    if (typingLineShown) {
        threadBottomSpacerAndAnchorTrailingHeight(typingLineShown = true, lineHeight = lineHeight) - lineHeight
    } else {
        ThreadMessageListEndFadeHeight
    }

/**
 * The line itself, on the composer's 20dp edge. It has no fade of its own: it sits on the list's
 * end fade ([ThreadMessageListEndFade] with `typingLineShown`), whose solid strip under it keeps the
 * sentence readable over messages scrolled under it. The typing sentence is announced once,
 * politely, when it changes (in a channel too: only typing is announced, as on the web).
 *
 * In a channel ([ThreadAgentTypingUi.workingNow]) the line says who is working here, typing
 * included ([threadWorkingLine]), and is a button named by its sentence that opens Working now
 * upward from the line, aligned to its start.
 */
@Composable
internal fun ThreadAgentTypingLine(typing: ThreadAgentTypingUi, modifier: Modifier = Modifier) {
    val typingSentence = formatAgentTypingSentence(agentTypingSentenceTemplates(), typing.agents.map { it.name })
    val workingNow = typing.workingNow
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(ThreadAgentTypingLineHeight)
                .threadAgentStatusOccupiesAboveComposer(),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (typingSentence.isNotEmpty()) {
            // The live region: the typing sentence alone (web `role="status"` keeps saying only who types).
            Box(
                Modifier.matchParentSize().clearAndSetSemantics {
                    contentDescription = typingSentence
                    liveRegion = LiveRegionMode.Polite
                }
            )
        }
        if (workingNow == null) {
            TypingLineContent(typing, typingSentence)
        } else {
            ChannelWorkingLineContent(typing, typingSentence, workingNow)
        }
    }
}

@Composable
internal fun ThreadAgentTypingFaces(serverId: String, agents: List<ThreadTypingAgent>) {
    if (agents.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy((-5).dp), verticalAlignment = Alignment.CenterVertically) {
        agents.take(ThreadAgentTypingMaxFaces).forEach { agent ->
            RaftMemberAvatar(
                identity = RaftMemberAvatarIdentity(MemberKind.Agent, agent.agentId, serverId),
                label = agent.name.toRaftAvatarLabel(),
                avatarSize = 19.dp,
                carriedAvatarWireValue = agent.avatarWireValue,
            )
        }
    }
}

@Composable
private fun TypingLineContent(typing: ThreadAgentTypingUi, sentence: String) {
    Row(
        modifier =
            Modifier.fillMaxWidth().height(ThreadAgentTypingLineHeight).raftSafeAreaHorizontalPadding().padding(horizontal = 20.dp)
                .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThreadAgentTypingFaces(serverId = typing.serverId, agents = typing.agents)
        LineSentence(sentence, Modifier.weight(1f, fill = false))
    }
}

@Composable
private fun LineSentence(sentence: String, modifier: Modifier = Modifier, underline: Boolean = false) {
    Text(
        text = sentence,
        style = RaftTheme.typography.footnote.let { if (underline) it.copy(textDecoration = TextDecoration.Underline) else it },
        color = RaftTheme.colors.foregroundMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** The working line's sentence from string resources (web `message.agentTyping.workingHere` / `typingAndOthers`). */
@Composable
internal fun threadWorkingLineSentence(line: ThreadWorkingLine, typingSentence: String): String =
    when (val sentence = line.sentence) {
        ThreadWorkingLineSentence.Typing -> typingSentence
        is ThreadWorkingLineSentence.WorkingHere ->
            if (sentence.count == 1) {
                stringResource(Res.string.thread_agent_working_here_one, sentence.count)
            } else {
                stringResource(Res.string.thread_agent_working_here_other, sentence.count)
            }
        is ThreadWorkingLineSentence.TypingAndOthers ->
            if (sentence.others == 1) {
                stringResource(Res.string.thread_agent_typing_and_others_one, typingSentence, sentence.others)
            } else {
                stringResource(Res.string.thread_agent_typing_and_others_other, typingSentence, sentence.others)
            }
    }

@Composable
private fun ChannelWorkingLineContent(typing: ThreadAgentTypingUi, typingSentence: String, workingNow: RaftWorkingNowSource) {
    val line = remember(typing.agents, typing.working) { threadWorkingLine(typing.agents, typing.working) }
    val sentence = threadWorkingLineSentence(line, typingSentence)
    var open by remember { mutableStateOf(false) }
    val anchorRef = remember { RaftLiveRootAnchorRef(identity = "thread-working-line") }
    var anchorResolver by remember { mutableStateOf<RaftPopoverAnchorResolver?>(null) }
    val interaction = rememberRaftInteractionSource()
    val hovered by interaction.collectIsHoveredAsStateDirect()
    val toggle = {
        anchorResolver = anchorRef.resolver(RaftPopoverLocalPoint.Exact(Offset.Zero))
        open = !open
    }
    Row(
        modifier = Modifier.fillMaxWidth().height(ThreadAgentTypingLineHeight).raftSafeAreaHorizontalPadding().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Web: `-mx-1 px-1 h-6 gap-1.5 rounded-control`, a button named by the sentence.
        Row(
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .offset(x = (-4).dp)
                    .raftCaptureLiveRootAnchor(anchorRef)
                    .clip(RoundedCornerShape(6.dp))
                    // Hover is the sentence's underline (below), so no hover fill; a press shows the wash.
                    .hoverable(interaction)
                    .raftClickable(onClick = toggle, shape = RoundedCornerShape(6.dp), tier = RaftHoverTier.None, interactionSource = interaction)
                    .clearAndSetSemantics {
                        contentDescription = sentence
                        role = Role.Button
                        onClick {
                            toggle()
                            true
                        }
                    }
                    .height(ThreadAgentTypingLineHeight)
                    .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftWorkingFaces(line.faces.workingNowFaces(), still = true)
            LineSentence(sentence, Modifier.weight(1f, fill = false), underline = hovered)
        }
    }
    if (open) {
        val anchor = anchorResolver?.resolveCurrentPlacement()
        if (anchor == null) {
            // The line left the screen under the popover: close it.
            LaunchedEffect(Unit) { open = false }
        } else {
            RaftWorkingNowPopover(
                anchor = anchor,
                items = line.faces,
                source = workingNow,
                onDismiss = { open = false },
                typingAgentIds = line.typingIds,
                upward = true,
            )
        }
    }
}
