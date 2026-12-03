package build.raft.app.assistant

import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.ConversationOpenResolution
import build.raft.app.ConversationOpenSource
import build.raft.app.ConversationOpenSourceMessageIdentity
import build.raft.app.HomeMessageOpenRequest
import build.raft.app.data.MyAssistantKey
import build.raft.app.data.MyAssistantState
import build.raft.app.data.PERSONAL_ASSISTANT_FEATURE_FLAG_KEY
import build.raft.app.data.RaftAssistantOtterHosts
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedMyAssistantStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.activeAssistantOtterHost
import build.raft.app.data.myAssistantState
import build.raft.app.data.rememberServerFeatureLatched
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.model.AgentStatus
import build.raft.app.model.ConversationKind
import build.raft.app.thread.ThreadAfterMotionEffect
import build.raft.app.model.ServerId
import build.raft.app.resolveOpenRequest
import build.raft.designsystem.components.LocalRaftPageCoverSignal
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

// The page side of the personal assistant's otter (web assistant/AssistantOtter.tsx
// `AssistantOtterAnchor` and assistantOtterState.ts): which composer it lies on, its mood's
// inputs, and what a press does: it opens the assistant's panel (ThreadAssistantPanel.kt). The
// view is RaftAssistantOtter.kt. Unlike the web there is no list-end band: the otter lies over
// the message list, which never moves for it (artin 11-03).

/**
 * One conversation's otter, when that conversation may carry it: its composer shows the otter
 * while [hostId] is the host it lies on ([hosts]).
 *
 * A press ([onOpen]) opens the assistant's panel over the page ([panelOpen]; web AssistantOtter
 * `open`), which shows [assistantName] with its meta line ([readsDms], [mood]) and [paused], and
 * the DM [dmChannelId] in [serverId]. [panelEmbed] goes to the conversation in the panel.
 */
@Stable
internal class ThreadAssistantOtter(
    val hostId: String,
    val hosts: RaftAssistantOtterHosts,
    val mood: RaftOtterMood,
    val scale: Float,
    val endInset: Dp,
    val onOpen: () -> Unit,
    val assistantName: String = "",
    val agentId: String = "",
    val serverId: String = "",
    val dmChannelId: String = "",
    val readsDms: Boolean = false,
    val paused: Boolean = false,
    val panelOpen: Boolean = false,
    /**
     * Whether the panel's window is on screen: [panelOpen], except while a page pushed over this
     * conversation covers it ([ThreadAssistantPanelState.covered]); it shows again on the way back.
     */
    val panelShown: Boolean = panelOpen,
    val onPanelOpenChange: (Boolean) -> Unit = {},
    val panelEmbed: ThreadAssistantPanelEmbed? = null,
    /** Where the otter rests on its composer: a wide window's panel opens above it. */
    val rest: ThreadAssistantOtterRest = ThreadAssistantOtterRest(),
)

/** The otter's rest box in window coordinates (web `restRef`), reported by the composer drawing it. */
@Stable
internal class ThreadAssistantOtterRest {
    var bounds: Rect? by mutableStateOf(null)
}

/** The current conversation's otter, or null where it has none. */
internal val LocalThreadAssistantOtter = compositionLocalOf<ThreadAssistantOtter?> { null }

/**
 * The DM the otter opens, when a composer of [conversationChannelId] may carry it (web
 * `AssistantOtterAnchor`'s `eligible`): the assistant is ready, its DM exists, and this is not
 * that DM (nor a thread in it: pass a reply thread's parent channel). Null: no otter.
 */
internal fun assistantOtterDmChannelId(state: MyAssistantState, conversationChannelId: String?): String? {
    val assistant = (state as? MyAssistantState.Ready)?.assistant ?: return null
    val dmChannelId = assistant.dmChannelId?.takeIf(String::isNotBlank) ?: return null
    val conversation = conversationChannelId?.takeIf(String::isNotBlank) ?: return null
    return dmChannelId.takeIf { it != conversation }
}

/**
 * The otter's mood from what the app knows (web `useAssistantOtterMood`):
 * - [agentStatus]: the assistant agent's status; thinking / working is `working`, offline `away`.
 * - [dmUnreadCount]: unread in the owner's DM with it (`new`).
 * - [paused]: a server owner or admin paused it (the agent's `assistantPausedAt`, web
 *   `useAssistantPause`): `away`, above everything else.
 * - [confirm]: an action card from it in the DM waits for its owner (`prepared` /
 *   `reconfirm_required`, web `hasWaitingActionCard`). The app reads the DM's messages only while
 *   the panel shows them (ThreadAssistantPanelEmbed); otherwise a waiting card shows as `new`
 *   through the unread count, as on web before the DM's messages are loaded.
 */
internal fun assistantOtterMood(
    agentStatus: AgentStatus?,
    dmUnreadCount: Int,
    paused: Boolean = false,
    confirm: Boolean = false,
): RaftOtterMood =
    raftOtterMood(
        paused = paused,
        confirm = confirm,
        unread = dmUnreadCount > 0,
        working = agentStatus == AgentStatus.Thinking || agentStatus == AgentStatus.Working,
        offline = agentStatus == AgentStatus.Offline,
    )

/** Whether the roster's [agentId] is a paused assistant (web `useAssistantPause(agentId) !== null`). */
internal fun SharedServerMembersEntry.assistantPaused(agentId: String): Boolean =
    membersById[agentId.trim()]?.assistantPausedAt?.isNotBlank() == true

/** Unread in [serverId]'s DM [channelId] as Home last read it; 0 when Home holds another server. */
internal fun SharedHomeState.directMessageUnreadCount(serverId: String, channelId: String): Int {
    val content = content as? SharedHomeContentState.Content ?: return 0
    val snapshot = content.snapshot
    if (snapshot.server.id.value != serverId) return 0
    return snapshot.directMessages.firstOrNull { it.channelId.value == channelId }?.unreadCount ?: 0
}

/** The assistant's DM from the otter: a typed DM identity, checked against the directory (the panel's conversation). */
internal fun assistantOtterDmOpenRequest(
    serverId: String,
    dmChannelId: String,
    conversationIdentityProvider: SharedConversationIdentityProvider?,
): HomeMessageOpenRequest? {
    val projection =
        conversationIdentityProvider
            ?.resolveProjection(ServerId(serverId), dmChannelId)
            ?.takeIf { it.serverId.isBlank() || it.serverId == serverId }
    if (projection != null && projection.conversationKind != ConversationKind.DirectMessage) return null
    val source =
        ConversationOpenSourceMessageIdentity(
            source = ConversationOpenSource.AssistantOtter,
            messageId = null,
            channelId = dmChannelId,
            conversationKind = ConversationKind.DirectMessage,
        )
    val directory = listOfNotNull(projection).toSharedConversationDirectoryState()
    return (resolveOpenRequest(serverId, source, directory) as? ConversationOpenResolution.Resolved)?.request
}

/**
 * The otter for one conversation page (web `AssistantOtterAnchor`'s data side), or null where it
 * has none. Asks for "my assistant" only while the server's `personal_assistant` flag is on and
 * the viewer is not a guest.
 *
 * - [conversationChannelId]: the conversation's channel, a reply thread's parent channel.
 * - [wide]: a conversation in a wide window's detail pane (web desktop): a channel or DM composer
 *   takes the full-size otter; a reply thread keeps 80% (web ThreadPanel `scale={0.8}`), both
 *   over the send button's side.
 * - [pageActive]: false once another page covers this one (a page the panel's conversation
 *   opened). The panel stays open but hidden while covered ([ThreadAssistantPanelState]), so it
 *   never sits over a page it was not opened on, and shows again when this page is back on top.
 * - [threadParentMessageId] / [threadParentText]: in a reply thread, its parent message's id and
 *   text (while the page has it). Each open of the panel attaches this conversation (the thread,
 *   or [conversationChannelId]) to the DM's composer as a chip (ThreadAssistantContext.kt).
 */
@Composable
internal fun rememberThreadAssistantOtter(
    store: SharedMyAssistantStore,
    featureFlags: SharedServerFeatureFlags,
    serverMembersStore: SharedServerMembersStore?,
    homeState: SharedHomeState,
    serverId: String?,
    userId: String?,
    viewerIsGuest: Boolean,
    conversationChannelId: String?,
    hostId: String,
    wide: Boolean,
    replyThread: Boolean,
    pageActive: Boolean = true,
    threadParentMessageId: String? = null,
    threadParentText: String? = null,
): ThreadAssistantOtter? {
    val server = serverId?.takeIf(String::isNotBlank)
    val user = userId?.takeIf(String::isNotBlank)
    val flagEnabled = rememberServerFeatureLatched(featureFlags, server?.let(::ServerId), PERSONAL_ASSISTANT_FEATURE_FLAG_KEY)
    val key = if (server != null && user != null) MyAssistantKey(server, user) else null
    val shouldAsk = flagEnabled && !viewerIsGuest && key != null
    ThreadAfterMotionEffect(store, key, shouldAsk) {
        if (shouldAsk && key != null) store.ensureLoaded(key)
    }
    val answers by store.answers.collectAsState()
    val state =
        myAssistantState(
            viewerIsGuest = viewerIsGuest,
            flagDecisionPending = server != null && featureFlags.isDecisionPending(ServerId(server), PERSONAL_ASSISTANT_FEATURE_FLAG_KEY),
            flagEnabled = flagEnabled,
            answer = key?.let(answers::get),
        )
    val dmChannelId = assistantOtterDmChannelId(state, conversationChannelId)
    val agentId = (state as? MyAssistantState.Ready)?.assistant?.agentId?.takeIf { dmChannelId != null }
    val statusFlow =
        remember(serverMembersStore, server, agentId) {
            if (serverMembersStore == null || server == null || agentId == null) {
                flowOf(null)
            } else {
                serverMembersStore.memberStatusFlow(ServerId(server), agentId)
            }
        }
    val initialStatus =
        remember(serverMembersStore, server, agentId) {
            if (server == null || agentId == null) null else serverMembersStore?.currentMemberStatus(ServerId(server), agentId)
        }
    val status by statusFlow.collectAsState(initialStatus)
    // The pause rides on the agent payload; agent:updated refreshes the roster that carries it.
    val pausedFlow =
        remember(serverMembersStore, server, agentId) {
            if (serverMembersStore == null || server == null || agentId == null) {
                flowOf(false)
            } else {
                serverMembersStore.serverMembersEntryFlow(ServerId(server))
                    .map { it.assistantPaused(agentId) }
                    .distinctUntilChanged()
            }
        }
    val initialPaused =
        remember(serverMembersStore, server, agentId) {
            server != null && agentId != null &&
                serverMembersStore?.currentServerMembersEntry(ServerId(server))?.assistantPaused(agentId) == true
        }
    val paused by pausedFlow.collectAsState(initialPaused)
    // The panel (web AssistantOtter `open`), and a card waiting in the DM it shows (`confirm`).
    val panelState = rememberThreadAssistantPanelState(server, dmChannelId, pageActive)
    val panelOpen = panelState.open
    var waitingActionCard by remember(server, dmChannelId) { mutableStateOf(false) }
    LaunchedEffect(panelOpen) {
        // The DM's messages go with the panel: no card is known to wait once it closes.
        if (!panelOpen) waitingActionCard = false
    }
    // The conversation the otter lies on, as this page knows it now (web useAssistantContextRef):
    // the chip each open attaches to the DM's composer.
    val readsDms = (state as? MyAssistantState.Ready)?.assistant?.readsDms == true
    // The member directory is a key too: a DM's reference needs the peer's handle, and a cold
    // start (a notification straight into a DM) can open the panel before the directory loads.
    val initialServerMembersEntry =
        remember(serverMembersStore, server) {
            server?.let { serverMembersStore?.currentServerDirectoryEntry(ServerId(it)) }
        }
    val serverMembersEntry by
        remember(serverMembersStore, server) {
            if (serverMembersStore == null || server == null) {
                flowOf(null)
            } else {
                serverMembersStore.serverDirectoryEntryFlow(ServerId(server))
            }
        }.collectAsState(initialServerMembersEntry)
    val contextOrigin =
        remember(homeState.content, serverMembersEntry, server, conversationChannelId, threadParentMessageId, threadParentText, readsDms) {
            val channelId = conversationChannelId?.takeIf(String::isNotBlank)
            if (server == null || channelId == null) {
                null
            } else {
                homeState
                    .assistantContextConversation(server, channelId) { memberId ->
                        serverMembersEntry?.membersById?.get(memberId)
                    }
                    ?.let { conversation ->
                        assistantContextRef(
                            conversation = conversation,
                            thread =
                                threadParentMessageId?.takeIf(String::isNotBlank)?.let {
                                    AssistantContextThread(parentMessageId = it, parentText = threadParentText)
                                },
                            readsDms = readsDms,
                        )
                    }
            }
        }
    val contextAttachment = remember(server, dmChannelId) { ThreadAssistantContextAttachment() }
    SideEffect { contextAttachment.origin = contextOrigin }
    // The account's "Show the otter everywhere" (web `useOtterVisibleSetting`): off hides it on
    // every page and device; the DM still works. Not shown until the account's answer is known.
    val otterShown = rememberAssistantOtterShown(store, user, enabled = dmChannelId != null)
    if (server == null || dmChannelId == null || agentId == null || !otterShown) return null
    val assistant = (state as? MyAssistantState.Ready)?.assistant ?: return null
    val mood =
        assistantOtterMood(
            agentStatus = status?.status,
            dmUnreadCount = homeState.directMessageUnreadCount(server, dmChannelId),
            paused = paused,
            confirm = panelOpen && waitingActionCard,
        )
    val scale = if (wide && !replyThread) RaftAssistantOtterDefaults.WideScale else RaftAssistantOtterDefaults.PhoneScale
    val endInset = if (wide) RaftAssistantOtterDefaults.WideEndInset else RaftAssistantOtterDefaults.PhoneEndInset
    val panelEmbed =
        remember(agentId, server, dmChannelId, contextAttachment) {
            ThreadAssistantPanelEmbed(
                agentId = agentId,
                context = contextAttachment,
                onWaitingActionCard = { waitingActionCard = it },
            )
        }
    val rest = remember(server, dmChannelId) { ThreadAssistantOtterRest() }
    val panelShown = panelState.shown
    return remember(hostId, store, mood, scale, endInset, server, dmChannelId, assistant, paused, panelOpen, panelShown, panelEmbed, rest) {
        ThreadAssistantOtter(
            hostId = hostId,
            hosts = store.otterHosts,
            mood = mood,
            scale = scale,
            endInset = endInset,
            // The panel mounts on each open (web), so each open attaches the conversation afresh.
            onOpen = {
                contextAttachment.attach()
                panelState.requestOpen(true)
            },
            assistantName = assistant.name,
            agentId = agentId,
            serverId = server,
            dmChannelId = dmChannelId,
            readsDms = assistant.readsDms == true,
            paused = paused,
            panelOpen = panelOpen,
            panelShown = panelShown,
            onPanelOpenChange = { open ->
                if (open && !panelState.open) contextAttachment.attach()
                panelState.requestOpen(open)
            },
            panelEmbed = panelEmbed,
            rest = rest,
        )
    }
}

/**
 * Whether the assistant's panel is open on one conversation page (web AssistantOtter `open`). The
 * conversation page owns it ([rememberThreadAssistantPanelState]), so it lives as long as the page
 * does: a page pushed over the conversation (a task or thread opened from the panel's DM) only
 * hides the panel ([covered]); Back to the conversation shows it again. Only the person closes it
 * (collapse, the scrim, a drag down, Back while the panel is on top).
 */
@Stable
internal class ThreadAssistantPanelState {
    var open: Boolean by mutableStateOf(false)
        private set

    /** A page pushed over this one covers it: the panel's window is gone, the panel still open. */
    var covered: Boolean by mutableStateOf(false)
        private set

    /** Whether the panel's window is on screen. */
    val shown: Boolean get() = open && !covered

    fun requestOpen(value: Boolean) {
        // The panel's window asks to close as its page is covered (RaftWindowDialog, the popover
        // both close on the page cover signal): that only hides it.
        if (!value && covered) return
        if (value) covered = false
        open = value
    }

    /** The page is about to be covered by a pushed page ([build.raft.designsystem.components.RaftPageCoverSignal]). */
    fun onPageCovered() {
        if (open) covered = true
    }

    /** The page is on top again. */
    fun onPageActive() {
        covered = false
    }
}

/**
 * The panel's [ThreadAssistantPanelState] for one conversation page, keyed by the assistant's DM
 * ([serverId], [dmChannelId]). Listens to the page's cover signal from its first composition, so
 * it hears a push before the panel's own window (registered only once the panel opens) asks to
 * close; [pageActive] back to true shows a covered panel again.
 */
@Composable
internal fun rememberThreadAssistantPanelState(
    serverId: String?,
    dmChannelId: String?,
    pageActive: Boolean,
): ThreadAssistantPanelState {
    val state = remember(serverId, dmChannelId) { ThreadAssistantPanelState() }
    val signal = LocalRaftPageCoverSignal.current
    DisposableEffect(signal, state) {
        val registration = signal?.register { state.onPageCovered() }
        onDispose { registration?.unregister() }
    }
    LaunchedEffect(state, pageActive) {
        if (pageActive) state.onPageActive()
    }
    return state
}

/**
 * Whether the account shows the otter over every page ([SharedMyAssistantStore.otterPrefs]),
 * asked once per account while [enabled] (the otter could show). A store without the setting
 * always shows it.
 */
@Composable
internal fun rememberAssistantOtterShown(store: SharedMyAssistantStore, userId: String?, enabled: Boolean): Boolean {
    val prefs = store.otterPrefs ?: return true
    val account = userId?.trim()?.takeIf(String::isNotEmpty)
    LaunchedEffect(prefs, account, enabled) {
        if (enabled && account != null) prefs.ensureLoaded(account)
    }
    val state by prefs.state.collectAsState()
    return account != null && state.accountId == account && state.visible == true
}

/**
 * The composer frame's edge (web MessageInput `frameEdge` with `AssistantOtterAnchor`): registers
 * this composer while it is shown, takes the otter when focused, and draws it while it lies here.
 * Goes in the composer frame's own box, after the frame.
 */
@Composable
internal fun ThreadAssistantOtterFrameEdge(
    otter: ThreadAssistantOtter,
    composing: Boolean,
    focused: Boolean,
    /**
     * The height of what is stacked on the composer frame (measured by the composer: a mention's
     * Add / Notify / Ignore card, the attachment tray): the otter lies on top of it, so it covers
     * none of its buttons (web `useNoticesLift`, Artea #proj-assistant:#24).
     */
    lift: Dp = 0.dp,
    animateEntrance: Boolean = true,
) {
    DisposableEffect(otter.hosts, otter.hostId) {
        otter.hosts.register(otter.hostId)
        onDispose { otter.hosts.unregister(otter.hostId) }
    }
    // Focus in this composer: the person is using it.
    LaunchedEffect(otter.hosts, otter.hostId, focused) {
        if (focused) otter.hosts.activate(otter.hostId)
    }
    val order by otter.hosts.order.collectAsState()
    if (order.activeAssistantOtterHost() != otter.hostId) return
    RaftAssistantOtter(
        mood = otter.mood,
        // Into the composer while the person types (out again once sent or cleared), and further while its panel is open.
        tuck = threadAssistantOtterTuck(composing = composing, panelOpen = otter.panelOpen),
        onClick = otter.onOpen,
        modifier = Modifier.fillMaxWidth().testTag(ThreadAssistantOtterTestTag),
        scale = otter.scale,
        endInset = otter.endInset,
        animateEntrance = animateEntrance,
        lift = lift,
        onRestBounds = { otter.rest.bounds = it },
    )
}

/** Web `data-[open]` over `data-composing`: the panel's tuck wins. */
internal fun threadAssistantOtterTuck(composing: Boolean, panelOpen: Boolean): RaftOtterTuck =
    when {
        panelOpen -> RaftOtterTuck.PanelOpen
        composing -> RaftOtterTuck.Composing
        else -> RaftOtterTuck.None
    }

/** A composer host's id for [RaftAssistantOtterHosts], unique for the page's lifetime (web `useId`). */
@OptIn(ExperimentalUuidApi::class)
internal fun newAssistantOtterHostId(): String = "thread-otter-${Uuid.random()}"

/** Web `data-composing`: text (not only whitespace) or an attachment in the composer. */
internal fun threadComposerComposing(text: String, attachmentCount: Int): Boolean =
    text.isNotBlank() || attachmentCount > 0

/** Web `data-testid="assistant-otter"`. */
internal const val ThreadAssistantOtterTestTag = "assistant-otter"
