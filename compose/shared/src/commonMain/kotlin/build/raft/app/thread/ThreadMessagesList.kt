@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable

import build.raft.app.LocalThreadComposerFloatStack
import build.raft.app.nav.LocalRaftStackPageLeaving
import build.raft.app.post
import build.raft.app.shell.postAdaptiveTrace
import build.raft.app.raftPlatformThreadImeProgrammaticViewportPolicy
import build.raft.app.resources.*
import build.raft.app.touchListenerWithConfiguration
import build.raft.app.RAFT_ADAPTIVE_DETAIL_IDENTITY_KEY
import build.raft.app.shell.RAFT_ADAPTIVE_DETAIL_READY_EVENT
import build.raft.app.RAFT_ADAPTIVE_DETAIL_SHELL_ID
import build.raft.app.RaftAdaptiveDetailCloseRequest
import build.raft.app.shell.RaftAdaptiveReadyGate
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.RaftMemberModelLabelResolver
import build.raft.app.RaftScrollFrameSignalEffect
import build.raft.app.TouchType
import build.raft.app.available
import build.raft.app.data.ThreadFindIntent
import build.raft.app.base.Utils
import build.raft.app.data.RaftEventBus
import build.raft.app.data.map
import build.raft.app.shell.evaluateRaftAdaptiveReadyGate
import build.raft.app.shell.formatAdaptiveTraceLine
import build.raft.app.get
import build.raft.app.data.SharedAdaptiveScrollAnchor
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.EnsureServerModelLabelCatalog
import build.raft.app.data.SharedMessageTranslationState
import build.raft.app.data.SharedMessageTranslationStore
import build.raft.app.model.MemberProfile
import build.raft.app.markdown.ThreadMarkdownTag
import build.raft.app.markdown.RaftMarkdownDocumentWarmContext
import build.raft.app.markdown.RaftMarkdownDocumentWarmRequest
import build.raft.app.markdown.prepareRaftMarkdownFullRendererBodies
import build.raft.app.markdown.warmRaftMarkdownRichTextDocuments
import build.raft.designsystem.text.LocalRaftTextAutospace
import build.raft.app.messages
import build.raft.app.model.TaskStatus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import build.raft.app.nav.RaftConversationOpenAttribution
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import build.raft.app.compat.ui.keyboardDismissModeInteractiveIOS
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.shell.AppShellScrollToTopRequestFence
import build.raft.app.EmptyRaftAgentStatusResolver
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.EmptyRaftMemberModelLabelResolver
import build.raft.app.LocalTaskConversationHeadRow
import build.raft.app.MemberDetailIdentity
import build.raft.app.RAFT_ADAPTIVE_DETAIL_GENERATION
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/** Unread-thread jump (task #73): the least space kept below the parent's replies summary block. */
internal val ThreadRepliesFocusMinBottomReserve = 96.dp

/** Test-only composition observer for [ThreadMessagesListContent] (`#proj-mobile:#460`); null in production. */
internal val LocalThreadMessagesListCompositionObserver =
    staticCompositionLocalOf<((threadInstanceKey: String) -> Unit)?> { null }
internal val DefaultThreadComposerPixelProbe: suspend (Float, Float, Float, Float, Long) -> JSONObject? =
    { _, _, _, _, _ -> null }

/**
 * task #346: state payload of [ThreadMessagesList]. See RaftStructuralHomeShellData for why
 * the flat parameter list had to be grouped (Android dex verifier rejects the
 * un-minified giant composable frame on API 34/36 builds).
 */
@Stable
private data class ThreadMessagesListData(
    val threadInstanceKey: String,
    val routeActive: Boolean,
    val hostForeground: Boolean,
    val renderConfig: ThreadTimelineRenderConfig,
    val messageBodyTextStyle: TextStyle,
    val timelineSlice: ThreadTimelineSlice,
    val replyMetadataByParentId: Map<String, ThreadReplyMetadata>,
    val activeReplyDraftParentMessageIds: Set<String>,
    val composerKeyboardInsetDp: Float,
    val composerKeyboardInsetDpState: State<Float>?,
    val linkedTasksProjection: ThreadLinkedTasksProjection, // Task #258: server-scoped identity directory for the inline task detail // panel's assignee row (same pool the thread Tasks tab filters use).,
    val taskAssigneeOptions: List<MemberProfile>,
    val highlightedMentions: Set<String>,
    val inlineReplyParticipantsById: Map<String, RaftThreadMemberItem>,
    val pendingActionCardIds: Set<String>,
    val attachmentOpenStates: Map<String, ThreadAttachmentOpenUiState>,
    val writeActionsEnabled: Boolean,
    val currentServerSlug: String?,
    val contentExtrasVisible: Boolean,
    val longMessageCollapseEnabled: Boolean,
    val longMessageAutoFoldEnabledOverride: Boolean? = null,
    val jumpInputs: ThreadJumpInputs,
    val newMessageMenuEnabled: Boolean,
    val inlineSearchVisible: Boolean,
    val markdownTagContextSignature: String,
    val activeMarkdownTagKey: String?,
    val onThreadEvent: ThreadEventHandler,
    val shareSelectionActive: Boolean,
    val shareSelectionCaptureActive: Boolean,
    val shareSelectionCaptureAnchorMessageId: String?,
    val shareSelectionCaptureAnchorBeforeTarget: Boolean,
    val shareSelectionCaptureTailPaddingActive: Boolean,
    val shareSelectionCaptureScrollOffsetPx: Int,
    val headerScrollToTopRequest: Int,
    val selectedShareMessageIds: Set<String>,
    val shareSelectToHere: ThreadShareSelectToHere?,
    val translationStore: SharedMessageTranslationStore?,
    /** A4 destination contract: non-null marks this list as a detail-pane child. */
    val adaptiveCloseRequest: RaftAdaptiveDetailCloseRequest?,
    val adaptiveStoreScope: RaftShellStoreScope,
    val adaptiveEventBus: RaftEventBus?,
    /** Shared READY-posted flag owned by ThreadChatTabContent (A4 detail contract). */
    val adaptiveReadyPosted: MutableState<Boolean>?,
)

/** task #346: callback payload of [ThreadMessagesList]. See ThreadMessagesListData. */
@Immutable
private data class ThreadMessagesListCallbacks(
    val agentStatusResolver: RaftAgentStatusResolver,
    val memberAvatarResolver: RaftMemberAvatarResolver,
    val memberModelLabelResolver: RaftMemberModelLabelResolver,
    val isMarkdownTagValid: (ThreadMarkdownTag) -> Boolean,
    val resolveMarkdownTagLabel: ((ThreadMarkdownTag) -> String)?,
    val onLoadNewer: suspend () -> ThreadNewerPageLoadOutcome,
    val onJumpToLatest: suspend () -> ThreadLatestJumpOutcome,
    val onOpenMember: (MemberDetailIdentity) -> Unit,
    val onExternalAuthor: (RaftThreadMessageItem) -> Unit,
    val onMentionAuthor: (ThreadMentionTarget) -> Unit,
    val onOpenMarkdownTag: (ThreadMarkdownTag, String) -> Unit,
    val onOpenMarkdownUrl: (String) -> Unit,
    val quotedPermalinkLoader: ThreadQuotedPermalinkLoader?,
    val diagnosticsLogger: (String) -> Unit,
    val onComposerLayoutProbe: (phase: String, metadata: Map<String, String>) -> Unit,
    val onComposerPixelProbe: suspend (Float, Float, Float, Float, Long) -> JSONObject?,
    val onShareSelectionBounds: (String, ThreadShareCaptureRect?) -> Unit,
    val onEnterShareSelection: (String) -> Unit,
    val onForwardMessage: (String) -> Unit,
    val onToggleShareSelection: (String) -> Unit,
    val onOpenForwardBundle: (String) -> Unit,
    val onThreadContentReady: () -> Unit,
    val onVisibleReadTailChange: (Int?) -> Unit,
    val onViewportFollowsLatestChange: (Boolean) -> Unit,
)

@Composable
internal fun ThreadMessagesList(
    threadInstanceKey: String,
    routeActive: Boolean,
    hostForeground: Boolean,
    renderConfig: ThreadTimelineRenderConfig,
    messageBodyTextStyle: TextStyle,
    timelineSlice: ThreadTimelineSlice,
    replyMetadataByParentId: Map<String, ThreadReplyMetadata>,
    activeReplyDraftParentMessageIds: Set<String>,
    composerKeyboardInsetDp: Float = 0f,
    composerKeyboardInsetDpState: State<Float>? = null,
    linkedTasksProjection: ThreadLinkedTasksProjection,
    // Task #258: server-scoped identity directory for the inline task detail
    // panel's assignee row (same pool the thread Tasks tab filters use).
    taskAssigneeOptions: List<MemberProfile> = emptyList(),
    highlightedMentions: Set<String>,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    memberModelLabelResolver: RaftMemberModelLabelResolver = EmptyRaftMemberModelLabelResolver,
    inlineReplyParticipantsById: Map<String, RaftThreadMemberItem> = emptyMap(),
    pendingActionCardIds: Set<String> = emptySet(),
    attachmentOpenStates: Map<String, ThreadAttachmentOpenUiState> = emptyMap(),
    writeActionsEnabled: Boolean = true,
    currentServerSlug: String? = null,
    contentExtrasVisible: Boolean = true,
    longMessageCollapseEnabled: Boolean = false,
    longMessageAutoFoldEnabledOverride: Boolean? = null,
    jumpInputs: ThreadJumpInputs = ThreadJumpInputs(),
    newMessageMenuEnabled: Boolean = false,
    inlineSearchVisible: Boolean = false,
    isMarkdownTagValid: (ThreadMarkdownTag) -> Boolean = ::defaultThreadMarkdownTagIsValid,
    markdownTagContextSignature: String = "",
    resolveMarkdownTagLabel: ((ThreadMarkdownTag) -> String)? = null,
    activeMarkdownTagKey: String? = null,
    onThreadEvent: ThreadEventHandler,
    onLoadNewer: suspend () -> ThreadNewerPageLoadOutcome,
    onJumpToLatest: suspend () -> ThreadLatestJumpOutcome,
    onOpenMember: (MemberDetailIdentity) -> Unit,
    onExternalAuthor: (RaftThreadMessageItem) -> Unit = {},
    onMentionAuthor: (ThreadMentionTarget) -> Unit,
    onOpenMarkdownTag: (ThreadMarkdownTag, String) -> Unit,
    onOpenMarkdownUrl: (String) -> Unit,
    quotedPermalinkLoader: ThreadQuotedPermalinkLoader? = null,
    diagnosticsLogger: (String) -> Unit = {},
    onComposerLayoutProbe: (phase: String, metadata: Map<String, String>) -> Unit = { _, _ -> },
    onComposerPixelProbe: suspend (Float, Float, Float, Float, Long) -> JSONObject? = DefaultThreadComposerPixelProbe,
    shareSelectionActive: Boolean = false,
    shareSelectionCaptureActive: Boolean = false,
    shareSelectionCaptureAnchorMessageId: String? = null,
    shareSelectionCaptureAnchorBeforeTarget: Boolean = false,
    shareSelectionCaptureTailPaddingActive: Boolean = false,
    shareSelectionCaptureScrollOffsetPx: Int = ThreadShareCaptureTopScrollOffsetPx,
    headerScrollToTopRequest: Int = 0,
    selectedShareMessageIds: Set<String> = emptySet(),
    shareSelectToHere: ThreadShareSelectToHere? = null,
    onShareSelectionBounds: (String, ThreadShareCaptureRect?) -> Unit = { _, _ -> },
    onEnterShareSelection: (String) -> Unit = {},
    onForwardMessage: (String) -> Unit = {},
    onToggleShareSelection: (String) -> Unit = {},
    onOpenForwardBundle: (String) -> Unit = {},
    translationStore: SharedMessageTranslationStore? = null,
    onThreadContentReady: () -> Unit = {},
    onVisibleReadTailChange: (Int?) -> Unit = {},
    onViewportFollowsLatestChange: (Boolean) -> Unit = {},
    adaptiveCloseRequest: RaftAdaptiveDetailCloseRequest? = null,
    adaptiveStoreScope: RaftShellStoreScope = RaftShellStoreScope.Legacy,
    adaptiveEventBus: RaftEventBus? = null,
    adaptiveReadyPosted: MutableState<Boolean>? = null
)
 {
    // #proj-mobile:#269: list recompositions and the first composition with messages, for the
    // nav transition's attribution fields (a no-op unless the Android frame probe installed a clock).
    SideEffect { RaftConversationOpenAttribution.onMessageListComposed(timelineSlice.messages.size) }
    ThreadMessagesListContent(
        modifier = Modifier,
        data =
            ThreadMessagesListData(
                threadInstanceKey = threadInstanceKey,
                routeActive = routeActive,
                hostForeground = hostForeground,
                renderConfig = renderConfig,
                messageBodyTextStyle = messageBodyTextStyle,
                timelineSlice = timelineSlice,
                replyMetadataByParentId = replyMetadataByParentId,
                activeReplyDraftParentMessageIds = activeReplyDraftParentMessageIds,
                composerKeyboardInsetDp = composerKeyboardInsetDp,
                composerKeyboardInsetDpState = composerKeyboardInsetDpState,
                linkedTasksProjection = linkedTasksProjection,
                taskAssigneeOptions = taskAssigneeOptions,
                highlightedMentions = highlightedMentions,
                inlineReplyParticipantsById = inlineReplyParticipantsById,
                pendingActionCardIds = pendingActionCardIds,
                attachmentOpenStates = attachmentOpenStates,
                writeActionsEnabled = writeActionsEnabled,
                currentServerSlug = currentServerSlug,
                contentExtrasVisible = contentExtrasVisible,
                longMessageCollapseEnabled = longMessageCollapseEnabled,
                longMessageAutoFoldEnabledOverride = longMessageAutoFoldEnabledOverride,
                jumpInputs = jumpInputs,
                newMessageMenuEnabled = newMessageMenuEnabled,
                inlineSearchVisible = inlineSearchVisible,
                markdownTagContextSignature = markdownTagContextSignature,
                activeMarkdownTagKey = activeMarkdownTagKey,
                onThreadEvent = onThreadEvent,
                shareSelectionActive = shareSelectionActive,
                shareSelectionCaptureActive = shareSelectionCaptureActive,
                shareSelectionCaptureAnchorMessageId = shareSelectionCaptureAnchorMessageId,
                shareSelectionCaptureAnchorBeforeTarget = shareSelectionCaptureAnchorBeforeTarget,
                shareSelectionCaptureTailPaddingActive = shareSelectionCaptureTailPaddingActive,
                shareSelectionCaptureScrollOffsetPx = shareSelectionCaptureScrollOffsetPx,
                headerScrollToTopRequest = headerScrollToTopRequest,
                selectedShareMessageIds = selectedShareMessageIds,
                shareSelectToHere = shareSelectToHere,
                translationStore = translationStore,
                adaptiveCloseRequest = adaptiveCloseRequest,
                adaptiveStoreScope = adaptiveStoreScope,
                adaptiveEventBus = adaptiveEventBus,
                adaptiveReadyPosted = adaptiveReadyPosted,
            ),
        callbacks =
            ThreadMessagesListCallbacks(
                agentStatusResolver = agentStatusResolver,
                memberAvatarResolver = memberAvatarResolver,
                memberModelLabelResolver = memberModelLabelResolver,
                isMarkdownTagValid = isMarkdownTagValid,
                resolveMarkdownTagLabel = resolveMarkdownTagLabel,
                onLoadNewer = onLoadNewer,
                onJumpToLatest = onJumpToLatest,
                onOpenMember = onOpenMember,
                onExternalAuthor = onExternalAuthor,
                onMentionAuthor = onMentionAuthor,
                onOpenMarkdownTag = onOpenMarkdownTag,
                onOpenMarkdownUrl = onOpenMarkdownUrl,
                quotedPermalinkLoader = quotedPermalinkLoader,
                diagnosticsLogger = diagnosticsLogger,
                onComposerLayoutProbe = onComposerLayoutProbe,
                onComposerPixelProbe = onComposerPixelProbe,
                onShareSelectionBounds = onShareSelectionBounds,
                onEnterShareSelection = onEnterShareSelection,
                onForwardMessage = onForwardMessage,
                onToggleShareSelection = onToggleShareSelection,
                onOpenForwardBundle = onOpenForwardBundle,
                onThreadContentReady = onThreadContentReady,
                onVisibleReadTailChange = onVisibleReadTailChange,
                onViewportFollowsLatestChange = onViewportFollowsLatestChange,
            ),
    )
}

@Composable
private fun ThreadMessagesListContent(
    modifier: Modifier = Modifier,
    data: ThreadMessagesListData,
    callbacks: ThreadMessagesListCallbacks,
): Unit {
    LocalThreadImeFrameRecompositionProbe.current?.onMessagesListComposition(data.threadInstanceKey)
    val threadInstanceKey = data.threadInstanceKey
    LocalThreadMessagesListCompositionObserver.current?.invoke(threadInstanceKey)
    val routeActive = data.routeActive
    val hostForeground = data.hostForeground
    val renderConfig = data.renderConfig
    val messageBodyTextStyle = data.messageBodyTextStyle
    // Duplicate item keys crash the LazyColumn; drop them here so every consumer below (keys,
    // indexes, scroll targets) sees the same list. Logged once diagnosticsLogger is in scope.
    val messageListKeyDedupe =
        remember(data.timelineSlice.messages) {
            data.timelineSlice.messages.withUniqueMessageListKeys()
        }
    val timelineSlice =
        remember(data.timelineSlice, messageListKeyDedupe) {
            if (messageListKeyDedupe.droppedKeys.isEmpty()) {
                data.timelineSlice
            } else {
                data.timelineSlice.copy(messages = messageListKeyDedupe.messages)
            }
        }
    val replyMetadataByParentId = data.replyMetadataByParentId
    val activeReplyDraftParentMessageIds = data.activeReplyDraftParentMessageIds
    val composerKeyboardInsetDp = data.composerKeyboardInsetDp
    val composerKeyboardInsetDpState = data.composerKeyboardInsetDpState
    val linkedTasksProjection = data.linkedTasksProjection
    val taskAssigneeOptions = data.taskAssigneeOptions
    val highlightedMentions = data.highlightedMentions
    val agentStatusResolver = callbacks.agentStatusResolver
    val memberAvatarResolver = callbacks.memberAvatarResolver
    val memberModelLabelResolver = callbacks.memberModelLabelResolver
    val inlineReplyParticipantsById = data.inlineReplyParticipantsById
    val pendingActionCardIds = data.pendingActionCardIds
    val attachmentOpenStates = data.attachmentOpenStates
    val writeActionsEnabled = data.writeActionsEnabled
    val currentServerSlug = data.currentServerSlug
    val contentExtrasVisible = data.contentExtrasVisible
    val longMessageCollapseEnabled = data.longMessageCollapseEnabled
    val jumpInputs = data.jumpInputs
    val newMessageMenuEnabled = data.newMessageMenuEnabled
    val inlineSearchVisible = data.inlineSearchVisible
    val isMarkdownTagValid = callbacks.isMarkdownTagValid
    val markdownTagContextSignature = data.markdownTagContextSignature
    val resolveMarkdownTagLabel = callbacks.resolveMarkdownTagLabel
    val activeMarkdownTagKey = data.activeMarkdownTagKey
    val onThreadEvent = data.onThreadEvent
    val onLoadNewer = callbacks.onLoadNewer
    val onJumpToLatest = callbacks.onJumpToLatest
    val onOpenMember = callbacks.onOpenMember
    val onExternalAuthor = callbacks.onExternalAuthor
    val onMentionAuthor = callbacks.onMentionAuthor
    val onOpenMarkdownTag = callbacks.onOpenMarkdownTag
    val onOpenMarkdownUrl = callbacks.onOpenMarkdownUrl
    val quotedPermalinkLoader = callbacks.quotedPermalinkLoader
    val diagnosticsLogger = callbacks.diagnosticsLogger
    if (messageListKeyDedupe.droppedKeys.isNotEmpty()) {
        LaunchedEffect(messageListKeyDedupe) {
            diagnosticsLogger(
                "thread_message_list_duplicate_keys_dropped level=warn " +
                    "instance=$threadInstanceKey dropped=${messageListKeyDedupe.droppedKeys.size} " +
                    "keys=${messageListKeyDedupe.droppedKeys.distinct().take(5).joinToString(",")}"
            )
        }
    }
    val onComposerLayoutProbe = callbacks.onComposerLayoutProbe
    val onComposerPixelProbe = callbacks.onComposerPixelProbe
    val shareSelectionActive = data.shareSelectionActive
    val shareSelectionCaptureActive = data.shareSelectionCaptureActive
    val shareSelectionCaptureAnchorMessageId = data.shareSelectionCaptureAnchorMessageId
    val shareSelectionCaptureAnchorBeforeTarget = data.shareSelectionCaptureAnchorBeforeTarget
    val shareSelectionCaptureTailPaddingActive = data.shareSelectionCaptureTailPaddingActive
    val shareSelectionCaptureScrollOffsetPx = data.shareSelectionCaptureScrollOffsetPx
    val headerScrollToTopRequest = data.headerScrollToTopRequest
    val selectedShareMessageIds = data.selectedShareMessageIds
    val shareSelectToHere = data.shareSelectToHere
    val onShareSelectionBounds = callbacks.onShareSelectionBounds
    val onEnterShareSelection = callbacks.onEnterShareSelection
    val onForwardMessage = callbacks.onForwardMessage
    val onToggleShareSelection = callbacks.onToggleShareSelection
    val onOpenForwardBundle = callbacks.onOpenForwardBundle
    val translationStore = data.translationStore
    val onThreadContentReady = callbacks.onThreadContentReady
    val adaptiveCloseRequest = data.adaptiveCloseRequest
    val adaptiveStoreScope = data.adaptiveStoreScope
    val adaptiveEventBus = data.adaptiveEventBus
    val onVisibleReadTailChange = callbacks.onVisibleReadTailChange
    val onViewportFollowsLatestChange = callbacks.onViewportFollowsLatestChange
    // A4 destination side (task #18, spec §9): the ReadyImmediately leg lives in
    // ThreadChatTabContent (empty-state branch never reaches this list); this level owns
    // the RestoreThenReady leg — anchor restore against the real list state, then READY.
    // Both share the same posted flag so READY cannot fire twice.
    val closeReq = adaptiveCloseRequest
    val adaptivePager = LocalActivity.current.getPager() as Pager
    val adaptiveSharedStores = remember(adaptivePager) {
        RaftSharedStoreRegistry.get(Utils.bridgeModule(adaptivePager.pagerId))
    }
    var localAdaptiveReadyPosted by remember(threadInstanceKey) { mutableStateOf(false) }
    val adaptiveReadyPosted = data.adaptiveReadyPosted
    // A4 restore (task #18): while a staged viewport anchor is pending for this destination,
    // the initial bottom-anchor loop must not dispatch FollowLatest — it races the restore and
    // re-pins the viewport to the latest item after scrollToItem already ran (v14 non-empty
    // counterexample: restored mid-list then snapped to A4FX-probe/001). The flag is seeded
    // synchronously at composition — the anchor is staged before the open request posts, so it
    // is already visible to the destination's first frame and the bottom-anchor effect's first
    // iteration sees the restore as in-flight rather than racing it.
    val adaptiveAnchorRestoreInFlightState = remember(threadInstanceKey) {
        mutableStateOf(
            run {
                val request = adaptiveCloseRequest ?: return@run false
                val identity =
                    adaptiveSharedStores
                        .adaptiveWorkspaceStore(adaptiveStoreScope)
                        .snapshot()
                        .workspace
                        ?.selection
                        ?.takeIf { sel -> sel.identity.key == request.identityKey }
                        ?.identity
                        ?: return@run false
                adaptiveSharedStores
                    .adaptiveScrollAnchorStore(adaptiveStoreScope)
                    .peek(adaptiveStoreScope.shellInstanceId, identity)
                    ?.let { !it.atLatest }
                    ?: false
            }
        )
    }
    var adaptiveAnchorRestoreInFlight by adaptiveAnchorRestoreInFlightState
    fun postDetailReadyTrace(hop: String, extra: JSONObject.() -> Unit = {}) {
        val request = closeReq ?: return
        // Hop extras must reach the device diagnostics line too — the event-bus trace has no
        // on-disk subscription, so a hop that carries its fields only via `extra` shows its
        // name in the JSONL but not the values (Jony's v14 review point).
        val extraJson = JSONObject().apply(extra).toString()
        diagnosticsLogger(
            formatAdaptiveTraceLine(
                side = "detail",
                hop = hop,
                identityKey = request.identityKey,
                generation = request.generation,
                extra =
                    "routeActive=$routeActive status=${timelineSlice.status} " +
                        "messagesCount=${timelineSlice.messages.size}" +
                        if (extraJson == "{}") "" else " extra=$extraJson",
            ),
        )
        adaptiveEventBus?.postAdaptiveTrace(
            side = "detail",
            hop = hop,
            identityKey = request.identityKey,
            generation = request.generation,
        ) {
            put("routeActive", routeActive)
            put("status", timelineSlice.status)
            put("messagesCount", timelineSlice.messages.size)
            extra()
        }
    }
    val taskHeadRow = LocalTaskConversationHeadRow.current
    if (timelineSlice.messages.isEmpty() && timelineSlice.originStatus == "none" && taskHeadRow == null) {
        ThreadAfterMotionEffect(threadInstanceKey, timelineSlice.status) {
            onThreadContentReady()
        }
        val emptyHiddenHistory = rememberThreadHiddenHistory(timelineSlice.historyChannelId)
        if (
            timelineSlice.status == "loading" ||
            threadEmptyStandInAwaitsFirstLoad(
                status = timelineSlice.status,
                durableLastKnown = timelineSlice.durableLastKnown,
                mainLoadFailed = timelineSlice.mainLoadFailed
            )
        ) {
            if (timelineSlice.loadingIndicatorRevealed) {
                ThreadLoadingState()
            }
        } else if (emptyHiddenHistory != null) {
            ThreadHistoryPaywallEmptyState(
                scope = timelineSlice.historyPaywallScope(),
                hidden = emptyHiddenHistory,
                timeContext = renderConfig.timeContext,
                onUpgrade = { onThreadEvent(ThreadOpenPlanBillingEvent, null, null, null) }
            )
        } else {
            ThreadStateMessage(
                localizedThreadStateTitle(timelineSlice.emptyTitle),
                localizedThreadStateDetail(timelineSlice.emptyDetail)
            )
        }
        return
    }
    val imeProgrammaticViewportPolicy =
        raftPlatformThreadImeProgrammaticViewportPolicy()
    val translationState =
        translationStore?.state?.collectAsState()?.value ?: SharedMessageTranslationState()
    if (translationStore != null) {
        ThreadAfterMotionEffect(threadInstanceKey, translationStore) {
            translationStore.ensureSettingsLoaded(force = false)
        }
        val translationBatchSignature =
            remember(translationState.settings.available, timelineSlice.messages, timelineSlice.originMessage, timelineSlice.originStatus) {
                if (!translationState.settings.available) {
                    ""
                } else {
                    timelineSlice.translationMessages().joinToString("|") { "${it.id}:${it.body.hashCode()}" }
                }
            }
        ThreadAfterMotionEffect(
            translationStore,
            translationBatchSignature,
            translationState.settings.available,
            translationState.settings.translationMode,
            translationState.settings.effectiveLanguage
        ) {
            if (!translationState.settings.available) return@ThreadAfterMotionEffect
            translationStore.requestAutoTranslations(
                timelineSlice.translationMessages()
                    .filter { it.isTranslationEligible(translationState.settings) }
                    .map { it.toTranslationCandidate() }
            )
        }
    }
    val messageIndexSignature =
        remember(timelineSlice.messages) {
            timelineSlice.messageIndexSignature()
        }
    val focusedMessageTargetSignature =
        remember(
            timelineSlice.focusedMessageId,
            timelineSlice.originStatus,
            timelineSlice.originMessage?.id,
            messageIndexSignature
        ) {
            timelineSlice.focusedMessageTargetSignature()
        }
    val renderPayload = timelineSlice
    // Web VirtualMessageTimeline sparseAnchor: task conversations and reply threads start at the
    // top when shorter than the viewport so there is no blank space above the head or the parent
    // message, while still opening at the newest message once they overflow the viewport. Only the
    // channel/DM timeline rests on the composer (web ChatPanel passes sparseAnchor="bottom"; the
    // thread panel keeps the default "top"; #proj-mobile #498: a parent and one reply sat under a
    // screen of blank space).
    val sparseTopAnchored =
        taskHeadRow != null || renderPayload.taskConversationSurface || renderPayload.replyThreadSurface
    val currentSparseTopAnchoredState = rememberUpdatedState(sparseTopAnchored)
    // Free plan: where the shown history starts, the history paywall replaces "Beginning of conversation".
    val listHiddenHistory = rememberThreadHiddenHistory(renderPayload.historyChannelId)
    val historyPaywall = listHiddenHistory?.takeIf { renderPayload.threadHistoryReachesStart() }
    val peerReadReceipts = LocalThreadPeerReadReceipts.current
    val dmReadStatusMessageId = renderPayload.dmReadStatusMessageId(peerReadReceipts)
    val agentTyping = LocalThreadAgentTyping.current
    val failedTurns = LocalThreadFailedTurns.current
    val workerConversation = LocalThreadWorkerConversation.current
    // The failed-turn / typing / working / Worker line over the list's end, and the room the end
    // makes for it: failed turns and typing win the shared bottom slot; the Worker line draws when
    // neither is showing. Not while "Generate image" captures the list.
    val activeWorkerConversation = if (agentTyping == null && failedTurns == null) workerConversation else null
    val agentTypingLineShown = (failedTurns != null || agentTyping != null || activeWorkerConversation != null) && !shareSelectionCaptureActive
    var measuredFailedTurnLineHeight by remember { mutableStateOf(ThreadAgentTypingLineHeight) }
    // agent_status_chips_v0 (#proj-mobile:#640): a failure or a channel's working line becomes one
    // 32dp row of chips; off, the text line as before.
    val agentStatusChipsEnabled = LocalThreadAgentStatusChips.current
    val bottomLine =
        threadBottomLine(
            chipsEnabled = agentStatusChipsEnabled,
            hasFailedTurns = failedTurns != null,
            hasTyping = agentTyping != null,
            channelWorking = agentTyping?.workingNow != null,
            hasWorkerLine = activeWorkerConversation != null,
        )
    val effectiveBottomLineHeight =
        when (bottomLine) {
            ThreadBottomLine.StatusChips -> ThreadAgentStatusRowHeight
            ThreadBottomLine.FailedTurnLine -> measuredFailedTurnLineHeight.coerceAtLeast(ThreadAgentTypingLineHeight)
            else -> ThreadAgentTypingLineHeight
        }
    // Option A (dm:@artin:#234, #proj-mobile:#665): keep the normal 16dp bottom spacer at rest
    // (zero idle blank gap), and dynamically add scrollable clearance ONLY for the active bottom
    // status row (status chips / typing / worker / failed-turn line). The floating mention card
    // floats directly above the composer and covers the status row / last message without changing
    // list bottom clearance, so showing/hiding it never shifts the list. When a status row is
    // active while visually hidden under the mention card, `effectiveBottomLineHeight` preserves
    // its Option A slot height so showing/dismissing the mention card causes zero list jump.
    val composerFloatStack = LocalThreadComposerFloatStack.current
    val activeFloatStackDockTopPadding =
        if (agentTypingLineShown) {
            (composerFloatStack?.dockTopPadding ?: 0.dp).coerceAtLeast(0.dp)
        } else {
            0.dp
        }
    val measuredStatusOverlayHeight =
        if (agentTypingLineShown) {
            ((composerFloatStack?.occupiedAboveComposer ?: 0.dp) - activeFloatStackDockTopPadding).coerceAtLeast(0.dp)
        } else {
            0.dp
        }
    val resolvedBottomLineHeight =
        if (agentTypingLineShown) {
            maxOf(effectiveBottomLineHeight, measuredStatusOverlayHeight)
        } else {
            0.dp
        }
    val listEndLine =
        threadListEndLine(
            chipsEnabled = agentStatusChipsEnabled,
            lineShown = agentTypingLineShown,
            lineHeight = resolvedBottomLineHeight,
        )
    // Task #1125: offline stand-in chrome (top inset + tip overlay), see threadOfflineLastKnownChrome.
    val offlineLastKnownChrome =
        threadOfflineLastKnownChrome(
            durableLastKnown = renderPayload.durableLastKnown,
            status = renderPayload.status,
            backgroundRefreshing = renderConfig.backgroundRefreshing,
            mainLoadFailed = renderPayload.mainLoadFailed
        )
    val unifiedMessageStoreEnabled =
        renderPayload.unifiedMessageStoreEnabled ||
            adaptiveSharedStores.isUnifiedMessageStoreEnabled(
                LocalThreadViewerServerId.current ?: adaptiveStoreScope.initialServerId,
            )
    val showTaskHeadRowItem = taskHeadRow != null
    val showOlderBoundaryItem = renderPayload.hasThreadHistoryBoundaryItem() || showTaskHeadRowItem
    val showReplyLoadingSkeleton =
        renderPayload.messages.isEmpty() &&
            (
                renderPayload.status == "loading" ||
                    threadEmptyStandInAwaitsFirstLoad(
                        status = renderPayload.status,
                        durableLastKnown = renderPayload.durableLastKnown,
                        mainLoadFailed = renderPayload.mainLoadFailed
                    )
            )
    val showReplyEmptyState =
        renderPayload.messages.isEmpty() &&
            (renderPayload.originStatus != "none" || showTaskHeadRowItem) &&
            !showReplyLoadingSkeleton
    val holdInitialBottomAnchorForEmptyTaskLoad =
        showTaskHeadRowItem && renderPayload.messages.isEmpty() && showReplyLoadingSkeleton
    val pinTopForEmptyTaskHead =
        showTaskHeadRowItem && renderPayload.messages.isEmpty() && !showReplyLoadingSkeleton
    val rawReplyLoadingSkeletonVisible = showReplyLoadingSkeleton && renderPayload.loadingIndicatorRevealed
    // Unified Message Sync Engine Phase 1b (RFC v8 §5) + #proj-mobile:#390:
    // Unifies originStatus, replyLoadingSkeleton, older, and newer into one single loading state
    // arbiter. When unifiedMessageStoreEnabled is ON:
    // - local facts/previews covering knownReplyCount -> silentFirstFrameCalibration -> 0 loaders;
    // - true cold miss -> at most 1 visible loading placeholder (<= 1, never 2 or 3).
    // When OFF, preserves legacy #390 boundary arbitration untouched.
    val olderBoundaryStatusSpec =
        if (renderPayload.hasThreadHistoryBoundaryItem()) {
            threadOlderMessagesStatusSpec(renderPayload)
        } else {
            null
        }
    val olderBoundaryLoading =
        olderBoundaryStatusSpec?.loading == true &&
            !(renderPayload.canLoadMoreBefore && renderPayload.olderMessagesStatus == "error") &&
            (renderPayload.canLoadMoreBefore || historyPaywall == null)
    val newerBoundaryLoading =
        !rawReplyLoadingSkeletonVisible &&
            renderPayload.canLoadMoreAfter &&
            renderPayload.newerMessagesStatus == "loading"
    val originLoading =
        renderPayload.hasThreadOriginItem() &&
            renderPayload.originStatus == "loading" &&
            renderPayload.originMessage == null
    val unifiedLoadingDecision =
        rememberThreadUnifiedLoadingDecision(
            threadInstanceKey = threadInstanceKey,
            unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
            silentFirstFrameCalibration = renderPayload.silentFirstFrameCalibration,
            originLoading = originLoading,
            replySkeletonLoading = rawReplyLoadingSkeletonVisible,
            olderLoading = olderBoundaryLoading,
            newerLoading = newerBoundaryLoading,
        )
    val replyLoadingSkeletonVisible = unifiedLoadingDecision.showReplyLoadingSkeleton
    val visibleBoundaryLoadingSlot = unifiedLoadingDecision.visibleBoundaryLoadingSlot
    val suppressOriginLoadingPlaceholder = originLoading && !unifiedLoadingDecision.showOriginLoadingPlaceholder
    val lazyItemCount =
        threadMessagesLazyItemCount(
            originStatus = renderPayload.originStatus,
            showHistoryBoundary = showOlderBoundaryItem,
            messagesCount = renderPayload.messages.size,
            canLoadMoreAfter = renderPayload.canLoadMoreAfter,
            showReplyEmptyState = showReplyEmptyState || showReplyLoadingSkeleton,
            showBottomScrollPadding = true
        )
    // Bottom-anchor signature: only the fields the anchor logic actually
    // reads. The previous remember keys listed the full payload message
    // list reference) which invalidated the cache on any list
    // replacement, even when the content was equivalent. Now the cache
    // is keyed on the content fields the underlying functions read.
    val latestItemIndex = remember(
        renderPayload.originStatus,
        renderPayload.messages.size,
        lazyItemCount
    ) {
        renderPayload.bottomScrollPaddingListItemIndex(lazyItemCount)
    }
    val latestMessageListItemIndex = renderPayload.latestMessageListItemIndex()
    val initialBottomAnchorTargetItemIndex =
        threadInitialBottomAnchorTargetItemIndex(
            latestMessageItemIndex = latestMessageListItemIndex,
            bottomPaddingItemIndex = latestItemIndex
        )
    val threadDensity = LocalDensity.current
    // Resolved once per composition, for the spacer row's height and for the scroll owners' trailing
    // padding below: both read this value, never the line's state themselves.
    val bottomSpacerAndAnchorTrailingHeight =
        threadBottomSpacerAndAnchorTrailingHeight(
            typingLineShown = listEndLine.shown,
            lineHeight = listEndLine.height,
        )
    val bottomSpacerHeightPx = with(threadDensity) { bottomSpacerAndAnchorTrailingHeight.roundToPx() }
    val initialBottomAnchorTrailingPaddingPx =
        if (latestMessageListItemIndex >= 0) {
            bottomSpacerHeightPx
        } else {
            0
        }
    // Decided once per list instance: re-mapping indices under a live list would be wrong.
    val reverseLayoutRequested = LocalThreadReverseLayout.current
    val reverseLayout = remember(threadInstanceKey) { reverseLayoutRequested }
    // Hands 9e3ca082: this state outlives the LazyColumn below (and its node); the LazyColumn's
    // detachSafeLazyListPrefetch drops a detached node's pending prefetch, which a later scroll
    // would otherwise cancel on that node and crash in requireOwner.
    val initialFocusedItemIndex =
        renderPayload
            .focusedMessageListItemIndex()
            .takeIf { it in 0 until lazyItemCount && !adaptiveAnchorRestoreInFlight }
            ?: -1
    val initialStartItemIndex =
        when {
            initialFocusedItemIndex >= 0 -> initialFocusedItemIndex
            showTaskHeadRowItem && renderPayload.messages.isEmpty() -> 0
            else -> -1
        }
    val threadListPrefetch = rememberDetachSafeLazyListPrefetch()
    val rawListState = rememberDetachSafeLazyListState(
        prefetch = threadListPrefetch,
        // Start at the cached focused target when present (#proj-mobile:#258) so Frame 1 never
        // paints the bottom of the conversation and jumps up (`focused_reanchor @ cache_rows_shown`).
        // Empty/loading task conversations also start at forward index 0 (the task head) so tall
        // task heads open at the title instead of the bottom spacer (#proj-mobile:#686).
        // Reversed lists then align the measured row synchronously before Frame 1 draws via
        // ThreadInitialFocusedPlacementOwner; non-focused opens still start at the latest viewport.
        initialFirstVisibleItemIndex =
            threadInitialFirstVisibleItemIndex(
                reverseLayout = reverseLayout,
                latestItemIndex = latestItemIndex,
                lazyItemCount = lazyItemCount,
                focusedItemIndex = initialStartItemIndex,
            )
    )
    val listState = remember(rawListState, reverseLayout) { ThreadListViewport(rawListState, reverseLayout) }
    val allowBottomAutoAnchorState = remember(threadInstanceKey) {
        mutableStateOf(initialFocusedItemIndex < 0)
    }
    var allowBottomAutoAnchor by allowBottomAutoAnchorState
    val initialBottomAnchorReadyState = remember(threadInstanceKey) {
        mutableStateOf(false)
    }
    var initialBottomAnchorReady by initialBottomAnchorReadyState
    // Non-empty destination path (continues the READY chain opened above): restore the
    // staged viewport anchor against this page's message ordering, then post READY. The
    // staged record is deliberately NOT consumed here: the shell consumes it only when the
    // native commit receipt reports `committed`, so a rejected or failed transfer keeps the
    // anchor available for a retry.

    val viewportControllerMutableState = remember(threadInstanceKey) {
        diagnosticsLogger("thread_viewport_state_init key=$threadInstanceKey")
        mutableStateOf(LazyViewportControllerState())
    }
    var viewportControllerState by viewportControllerMutableState
    val viewportLayoutGenerationState = remember(threadInstanceKey) { mutableStateOf(0L) }
    var viewportLayoutGeneration by viewportLayoutGenerationState
    val timelinePlacementTracker = remember(threadInstanceKey) { ThreadTimelinePlacementTracker() }
    LaunchedEffect(threadInstanceKey, renderPayload.messages.isEmpty()) {
        if (renderPayload.messages.isEmpty()) {
            timelinePlacementTracker.clear()
        }
    }
    val dispatchViewportEvent: (LazyViewportEvent) -> Unit = { event ->
        if (
            event is LazyViewportEvent.PointerDown ||
            event is LazyViewportEvent.FollowLatest ||
            event is LazyViewportEvent.PinTop ||
            event is LazyViewportEvent.PinTopImmediate
        ) {
            timelinePlacementTracker.clear()
        }
        val previousIntent = viewportControllerState.intent
        viewportControllerState = reduceLazyViewport(viewportControllerState, event)
        if (viewportControllerState.intent != previousIntent) {
            diagnosticsLogger(
                "thread_viewport_intent key=$threadInstanceKey event=${event::class.simpleName} " +
                    "from=${previousIntent.logTag()} to=${viewportControllerState.intent.logTag()}"
            )
        }
    }
    suspend fun awaitViewportCommandSettlement(commandId: LazyViewportCommandId) {
        snapshotFlow {
            viewportControllerState.epoch to viewportControllerState.pendingCommand?.id
        }.first { (epoch, pendingId) ->
            epoch != commandId.epoch || pendingId == null
        }
    }
    if (closeReq != null) {
        LaunchedEffect(closeReq, renderPayload.status, renderPayload.messages.size) {
            val request = closeReq
        val posted = adaptiveReadyPosted?.value ?: localAdaptiveReadyPosted
        if (posted) return@LaunchedEffect
        if (
            evaluateRaftAdaptiveReadyGate(
                posted,
                renderPayload.status,
                renderPayload.messages.size,
            ) != RaftAdaptiveReadyGate.RestoreThenReady
        ) {
            return@LaunchedEffect
        }
        postDetailReadyTrace("effect_enter")
        val identity =
            adaptiveSharedStores
                .adaptiveWorkspaceStore(adaptiveStoreScope)
                .snapshot()
                .workspace
                ?.selection
                ?.takeIf { sel -> sel.identity.key == request.identityKey }
                ?.identity
            ?: run {
                postDetailReadyTrace("selection_miss")
                if (adaptiveReadyPosted != null) {
                    adaptiveReadyPosted.value = true
                } else {
                    localAdaptiveReadyPosted = true
                }
                return@LaunchedEffect
            }
        val anchorStore = adaptiveSharedStores.adaptiveScrollAnchorStore(adaptiveStoreScope)
        val anchor = anchorStore.peek(adaptiveStoreScope.shellInstanceId, identity)
        // Success = the target message's item is visible AND sits at the staged
        // viewport-relative offset (item.offset, negative when scrolled above the top edge).
        // Comparing the target's own rendered offset — not firstVisibleItemIndex — keeps the
        // contract in one coordinate space and stays correct when the anchor is a partially
        // visible row above the top edge or a fully-visible row below it.
        fun verifyAnchorRestore(
            targetMessageId: String,
            targetIndex: Int,
            expectedItemOffsetPx: Int,
        ): Boolean {
            val settledIntent = viewportControllerState.intent as? LazyViewportIntent.Anchored
            if (settledIntent == null ||
                settledIntent.target != LazyViewportAnchorTarget.Message(targetMessageId)
            ) {
                postDetailReadyTrace("restore_rejected") {
                    put("anchorMessageId", targetMessageId)
                    put("reason", "intent_not_anchored")
                    put("intent", viewportControllerState.intent.logTag())
                }
                return false
            }
            val renderedItem =
                listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            if (renderedItem == null) {
                postDetailReadyTrace("restore_rejected") {
                    put("anchorMessageId", targetMessageId)
                    put("reason", "position_mismatch")
                    put("firstVisible", listState.firstVisibleItemIndex.toDouble())
                    put("targetIndex", targetIndex.toDouble())
                }
                return false
            }
            // 4px matches the focused-anchor session drift tolerance.
            if (kotlin.math.abs(renderedItem.offset - expectedItemOffsetPx) > 4) {
                postDetailReadyTrace("restore_rejected") {
                    put("anchorMessageId", targetMessageId)
                    put("reason", "offset_mismatch")
                    put("firstVisibleOffset", renderedItem.offset.toDouble())
                    put("expectedOffsetPx", expectedItemOffsetPx.toDouble())
                }
                return false
            }
            return true
        }
        if (anchor != null && !anchor.atLatest) {
            timelinePlacementTracker.clear()
            adaptiveAnchorRestoreInFlight = true
            val firstMessageIndex = renderPayload.firstMessageListItemIndex()
            val locatedIndex =
                anchor.messageId
                    ?.let { id -> renderPayload.messages.indexOfFirst { m -> m.id == id } }
                    ?.takeIf { it >= 0 }
                    ?.let { it + firstMessageIndex }
            if (locatedIndex != null) {
                postDetailReadyTrace("layout_wait_begin") {
                    put("anchorMessageId", anchor.messageId)
                    put("locatedIndex", locatedIndex.toDouble())
                }
                listState.awaitThreadMessagesLayoutFrame()
                postDetailReadyTrace("layout_wait_end")
                // Take viewport ownership through the controller, not a bare scroll: with intent
                // left at FollowingLatest, the next composer_inset_relayout replays
                // Mutation.InsetChange and yanks the restored viewport back to bottom. Anchored
                // (ExactOffset) makes later relayouts re-assert this message+offset instead
                // (forward list only; a reversed list keeps its rendered position, see
                // resolveThreadComposerInsetViewportAction).
                // Offset contract: anchor.messageOffsetPx is the captured LazyList item.offset
                // (viewport-relative, negative when scrolled above the top edge). The command
                // executor runs scrollToItem(index, -target.offset), so the event must carry the
                // raw item.offset — negating here would scroll the target BELOW the top and
                // surface the previous row as firstVisible (Jony r18: staged -37 → readback 17).
                viewportLayoutGeneration += 1L
                listState.noteDispatchOwner(ThreadViewportOwnerTag.AdaptiveRestore)
                dispatchViewportEvent(
                    LazyViewportEvent.Anchor(
                        target = LazyViewportAnchorTarget.Message(requireNotNull(anchor.messageId)),
                        offset = anchor.messageOffsetPx,
                        layoutGeneration = viewportLayoutGeneration,
                        placement = LazyViewportAnchorPlacement.ExactOffset,
                        fallback = LazyViewportAnchorFallback.Free
                    )
                )
                viewportControllerState.pendingCommand?.id?.let { awaitViewportCommandSettlement(it) }
                // Settlement returning is not proof of success: AnchorUnavailable settles too
                // (epoch bump + pending cleared, intent degrades to UserDragging). Gate READY on
                // intent still Anchored on the target and the readback actually showing it.
                // firstVisibleItemScrollOffset is always non-negative = -item.offset.
                if (
                    !verifyAnchorRestore(
                        requireNotNull(anchor.messageId),
                        locatedIndex,
                        anchor.messageOffsetPx,
                    )
                ) {
                    return@LaunchedEffect
                }
                postDetailReadyTrace("restore_applied") {
                    put("firstVisible", listState.firstVisibleItemIndex.toDouble())
                    put("firstVisibleOffset", listState.firstVisibleItemScrollOffset.toDouble())
                    put("anchorOffsetPx", anchor.messageOffsetPx.toDouble())
                    put("visibleItems", listState.layoutInfo.visibleItemsInfo.size.toDouble())
                    put("totalItems", listState.layoutInfo.totalItemsCount.toDouble())
                }
            } else if (
                anchor.fallbackIndex >= 0 &&
                anchor.fallbackIndex < (listState.layoutInfo.totalItemsCount.takeIf { it > 0 } ?: Int.MAX_VALUE)
            ) {
                postDetailReadyTrace("layout_wait_begin") {
                    put("anchorMessageId", "miss")
                    put("fallbackIndex", anchor.fallbackIndex.toDouble())
                }
                listState.awaitThreadMessagesLayoutFrame()
                postDetailReadyTrace("layout_wait_end")
                val fallbackMessageId =
                    renderPayload.messages
                        .getOrNull(anchor.fallbackIndex - firstMessageIndex)
                        ?.id
                if (fallbackMessageId != null) {
                    // Same ownership transfer as the located branch: intent must leave
                    // FollowingLatest or a later inset relayout replays Latest and yanks the
                    // restored viewport to bottom.
                    viewportLayoutGeneration += 1L
                    dispatchViewportEvent(
                        LazyViewportEvent.Anchor(
                            target = LazyViewportAnchorTarget.Message(fallbackMessageId),
                            offset = anchor.messageOffsetPx,
                            layoutGeneration = viewportLayoutGeneration,
                            placement = LazyViewportAnchorPlacement.ExactOffset,
                            fallback = LazyViewportAnchorFallback.Free
                        )
                    )
                    viewportControllerState.pendingCommand?.id?.let { awaitViewportCommandSettlement(it) }
                    if (
                        !verifyAnchorRestore(
                            fallbackMessageId,
                            anchor.fallbackIndex,
                            anchor.messageOffsetPx,
                        )
                    ) {
                        return@LaunchedEffect
                    }
                } else {
                    // No durable message identity at the fallback index — a bare scroll would
                    // leave intent at FollowingLatest and the next inset relayout would yank
                    // the viewport to bottom. Hold READY (same contract as restore_skipped):
                    // readyTimeout cancels the adoption and keeps source + anchor for retry.
                    postDetailReadyTrace("restore_skipped") {
                        put("anchorMessageId", anchor.messageId ?: "null")
                        put("fallbackIndex", anchor.fallbackIndex.toDouble())
                        put("reason", "no_message_at_fallback_index")
                        put("totalItems", listState.layoutInfo.totalItemsCount.toDouble())
                    }
                    return@LaunchedEffect
                }
                postDetailReadyTrace("restore_applied") {
                    put("restoreBasis", "fallback_index")
                    put("firstVisible", listState.firstVisibleItemIndex.toDouble())
                    put("firstVisibleOffset", listState.firstVisibleItemScrollOffset.toDouble())
                    put("anchorOffsetPx", anchor.messageOffsetPx.toDouble())
                    put("visibleItems", listState.layoutInfo.visibleItemsInfo.size.toDouble())
                    put("totalItems", listState.layoutInfo.totalItemsCount.toDouble())
                }
            } else {
                // Jony's v15 boundary: a staged anchor whose message is absent AND whose
                // fallback is out of range means the destination cannot honor the transfer —
                // READY would lie ("restored") and authorize the native commit that pops the
                // source. Hold READY; the caller's readyTimeout cancels the adoption and keeps
                // the source page + staged anchor for an explicit retry. Leave
                // adaptiveAnchorRestoreInFlight set so the bottom-anchor loop cannot claim the
                // viewport while the handoff is still pending.
                postDetailReadyTrace("restore_skipped") {
                    put("anchorMessageId", anchor.messageId ?: "null")
                    put("fallbackIndex", anchor.fallbackIndex.toDouble())
                    put("totalItems", listState.layoutInfo.totalItemsCount.toDouble())
                }
                return@LaunchedEffect
            }
            // The restore owns the viewport now: mark the initial bottom anchor settled and
            // disable auto-bottom so no in-loop FollowLatest or later auto-correction re-pins
            // the viewport to latest (in-flight coroutine exits on the next iteration).
            initialBottomAnchorReady = true
            allowBottomAutoAnchor = false
            adaptiveAnchorRestoreInFlight = false
        } else if (anchor != null) {
            // atLatest=true means the staged anchor sits at the bottom already — the default
            // bottom-anchor path can own the viewport without fighting the restore.
            adaptiveAnchorRestoreInFlight = false
        }
        if (adaptiveReadyPosted != null) {
            adaptiveReadyPosted.value = true
        } else {
            localAdaptiveReadyPosted = true
        }
        val eventBus = adaptiveEventBus ?: return@LaunchedEffect
        postDetailReadyTrace("ready_post")
        eventBus.post(
            eventName = RAFT_ADAPTIVE_DETAIL_READY_EVENT,
            eventData =
                JSONObject()
                    .put(RAFT_ADAPTIVE_DETAIL_SHELL_ID, request.shellInstanceId)
                    .put(RAFT_ADAPTIVE_DETAIL_IDENTITY_KEY, request.identityKey)
                    .put(RAFT_ADAPTIVE_DETAIL_GENERATION, request.generation.toDouble()),
            crossProcess = true,
            source = "adaptive_detail_ready",
        )
        }
    }
    // task #990 kill-switch: the kill-switch gates run inside long-lived
    // coroutines (the focused session's watch loop, the origin correction's
    // layout waits) that outlive the recomposition which delivered a new inset.
    // A captured Float parameter stays 0 forever inside them — which is exactly
    // the incident timing, where the keyboard rises milliseconds after the
    // session starts. The gates therefore read this state, whose value is live
    // at every read, without registering a composition read on ThreadMessagesListContent.
    val fallbackComposerKeyboardInsetDpState = rememberUpdatedState(composerKeyboardInsetDp)
    val liveComposerKeyboardInsetDpState = composerKeyboardInsetDpState ?: fallbackComposerKeyboardInsetDpState
    val measuredThreadViewportHeightDpState = remember { mutableStateOf(0f) }
    // Stable viewport height for lazy beyond-bounds / markdown preparse sizing (#proj-mobile:#460):
    // opening the keyboard temporarily compresses height at the same width; shrinking the overscan
    // window mid-animation would flip integer counts ~10 times and recompose ThreadMessagesListContent.
    // Width changes (rotation, split-screen, fold) or height growth still update immediately.
    val lazyWindowViewportHeightDpState = remember { mutableStateOf(0f) }
    val lazyWindowViewportWidthPxState = remember { mutableIntStateOf(0) }
    val viewportMeasurementReady by remember(threadInstanceKey) {
        derivedStateOf { threadViewportMeasurementReady(measuredThreadViewportHeightDpState.value) }
    }
    // Beyond-bounds budget of about one viewport, from the rows actually measured (0 = not yet).
    // Written only when the resulting item count changes, so scrolling does not churn this scope.
    // Frozen once initialized while the keyboard compresses the viewport so rows sliding past the
    // shrinking top edge do not nudge the average row height and flip the budget mid-animation.
    var measuredListBeyondBoundsItems by remember(threadInstanceKey) { mutableStateOf(0) }
    ThreadAfterMotionEffect(threadInstanceKey, listState, threadDensity.density) {
        val density = threadDensity.density
        var smoothedRowHeightPx = 0f
        snapshotFlow {
            val imeCompressed =
                liveComposerKeyboardInsetDpState.value > 0f ||
                    (lazyWindowViewportHeightDpState.value > 0f &&
                        measuredThreadViewportHeightDpState.value > 0f &&
                        measuredThreadViewportHeightDpState.value + 0.5f < lazyWindowViewportHeightDpState.value)
            if (imeCompressed && measuredListBeyondBoundsItems > 0) {
                null
            } else {
                threadAverageVisibleRowHeightPx(listState.raw.layoutInfo.visibleItemsInfo) to lazyWindowViewportHeightDpState.value
            }
        }
            .distinctUntilChanged()
            .collect { sample ->
                val (averageRowHeightPx, viewportHeightDp) = sample ?: return@collect
                if (averageRowHeightPx <= 0f || density <= 0f) return@collect
                smoothedRowHeightPx = threadSmoothedRowHeightPx(smoothedRowHeightPx, averageRowHeightPx)
                val next =
                    threadMeasuredBeyondBoundsItemCount(
                        viewportHeightDp = viewportHeightDp,
                        averageRowHeightDp = smoothedRowHeightPx / density
                    )
                if (next != measuredListBeyondBoundsItems) measuredListBeyondBoundsItems = next
            }
    }
    val threadLazyWindowConsumerCounts by remember(threadInstanceKey, lazyItemCount, measuredListBeyondBoundsItems) {
        derivedStateOf {
            threadLazyWindowConsumerCounts(
                itemCount = lazyItemCount,
                viewportHeightDp = lazyWindowViewportHeightDpState.value,
                measuredListBeyondBoundsItems = measuredListBeyondBoundsItems
            )
        }
    }
    val coroutineScope = rememberCoroutineScope()
    val imeTailPixelProbeRunner =
        remember(threadInstanceKey, coroutineScope) {
            ThreadImeTailPixelProbeRunner(coroutineScope)
        }
    // One key per message row for this list instance, stable across copies of a message that carry
    // different fields (randomId present or not): ThreadMessageListKeys.kt (#proj-mobile:#601).
    val messageListKeyRegistry = remember(threadInstanceKey) { ThreadMessageListKeyRegistry() }
    val messageListKeys =
        remember(messageListKeyRegistry, renderPayload.messages) {
            messageListKeyRegistry.keysFor(renderPayload.messages)
        }
    // Phase 1 (#172) instrumentation: per-Thread session marker that
    // uniquely identifies this Thread entry. Combined with the row-level
    // `LaunchedEffect(message.id, sessionMarker)` inside `items()`, this
    // yields exactly one log per row per Thread session, scoped to a
    // single session so later Threads do not see stale logs.
    val threadRowProbeSessionMarker = remember(threadInstanceKey) {
        ThreadRowProbeNextSessionId.value()
    }
    val firstViewportProbe = remember(threadInstanceKey) {
        ThreadFirstViewportProbe(threadRowProbeSessionMarker)
    }
    val imeTailDiagnosticsEnabled = LocalThreadImeTailDiagnosticsEnabled.current
    val imeTailDrawProbe = remember(threadInstanceKey, imeTailDiagnosticsEnabled) {
        ThreadImeTailDrawProbe(enabled = imeTailDiagnosticsEnabled)
    }
    val viewportPixelProbeBounds = remember(threadInstanceKey) { ThreadViewportPixelProbeBounds() }
    val firstViewportProbeActiveRef = remember(threadInstanceKey) { ThreadMutableBooleanRef(true) }
    val postFirstFrameBeyondBoundsEnabledRef = remember(threadInstanceKey) { ThreadMutableBooleanRef(false) }
    val menuState = remember(threadInstanceKey) { ThreadMessageMenuState() }
    // Only the user's own scroll closes the author popover: a programmatic scroll such as the
    // reading-anchor correction (ThreadReadingAnchorKeeper.kt) after a Save or a reaction must not.
    if (menuState.authorDescriptionPopover != null) {
        ThreadUserScrollEffect(listState.raw) {
            if (menuState.authorDescriptionPopover != null) menuState.authorDescriptionPopover = null
        }
    }

    val userScrollGeneration = remember(threadInstanceKey) { ThreadUserScrollGeneration() }
    // Expand reveal (ThreadExpandReveal.kt, artin dm:@artin:#151): after a user expand keeps its
    // control in place, this owner smoothly brings the opened content into view.
    val expandRevealOwner = remember(threadInstanceKey) { ThreadExpandRevealOwner() }
    // Long-message collapse: expanded ids, code-block expansion LRU, sticky Collapse arbitration,
    // and thresholds live for the whole thread open so rows keep state across scroll recycling.
    val longMessageAutoFoldEnabled =
        data.longMessageAutoFoldEnabledOverride ?: rememberLongMessageAutoFoldEnabled()
    val longMessageCollapseController =
        remember(threadInstanceKey) {
            RaftLongMessageCollapseController(
                initialAutoFoldEnabled = longMessageAutoFoldEnabled,
                initialCompactMode = longMessageCollapseEnabled,
            ).apply {
                autoExpand(renderPayload.focusedMessageId)
            }
        }
    LaunchedEffect(longMessageCollapseController, renderPayload.focusedMessageId, renderPayload.focusedMessageRequestNonce) {
        // A jump to a message shows it in full (its target may sit in the clipped part).
        longMessageCollapseController.autoExpand(renderPayload.focusedMessageId)
    }
    val longMessageItemHeights = remember(threadInstanceKey) { mutableMapOf<String, Int>() }
    val longMessageToggleRowPx = with(LocalDensity.current) { RaftLongMessageCollapseToggleRowDp.dp.roundToPx() }
    // Direct user action (docs/programmatic-scroll-ownership-contract.md): the toggled message's
    // top stays put and the change grows/shrinks downward. On the reversed list the message
    // becomes the reading anchor (`keepTappedRowForToggle` -> `keepReadingAnchorFor`, set below:
    // declared after this toggle); the forward list, and a collapse of a message whose top is
    // above the viewport (its top is brought back to the viewport top), request the raw position
    // in the same frame as the height change, and the viewport controller is re-anchored on the
    // message so later HeightChange replays agree.
    // Fences: an active scroll owns the viewport; a collapse while following the latest row
    // leaves bottom ownership alone.
    val keepTappedRowForLongMessageRef =
        remember(threadInstanceKey) {
            ThreadMutableCallbackRef<(String, Int, Boolean) -> Unit> { _, _, _ -> }
        }
    val latestReverseLayoutState = rememberUpdatedState(reverseLayout)
    val latestLongMessageToggleRowPxState = rememberUpdatedState(longMessageToggleRowPx)
    val latestDiagnosticsLoggerState = rememberUpdatedState(diagnosticsLogger)
    val latestDispatchViewportEventState = rememberUpdatedState(dispatchViewportEvent)
    val toggleLongMessage: (String, Int) -> Unit =
        remember(
            threadInstanceKey,
            timelinePlacementTracker,
            longMessageCollapseController,
            listState,
            viewportControllerMutableState,
            viewportLayoutGenerationState,
            expandRevealOwner,
            userScrollGeneration,
        ) {
            { messageId, listItemIndex ->
                val currentReverseLayout = latestReverseLayoutState.value
                val currentViewportState = viewportControllerMutableState.value
                val currentLayoutGeneration = viewportLayoutGenerationState.value
                timelinePlacementTracker.clear()
                val expanding = !longMessageCollapseController.isExpanded(messageId)
                val heightDelta = longMessageCollapseController.toggleHeightDelta(messageId, expanding)
                val forwardItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listItemIndex }
                val rawCount = listState.raw.layoutInfo.totalItemsCount
                val rawIndex = if (currentReverseLayout) reversedThreadListIndex(listItemIndex, rawCount) else listItemIndex
                val rawItem = listState.raw.layoutInfo.visibleItemsInfo.firstOrNull { it.index == rawIndex }
                longMessageCollapseController.setExpanded(messageId, expanding)
                if (forwardItem != null && !listState.isScrollInProgress) {
                    listState.noteUserNavigation()
                }
                val ownsViewport =
                    forwardItem != null &&
                        rawItem != null &&
                        !listState.isScrollInProgress &&
                        (expanding || currentViewportState.intent != LazyViewportIntent.FollowingLatest)
                val keptByReadingAnchor =
                    ownsViewport && forwardItem != null && currentReverseLayout && (expanding || forwardItem.offset >= 0)
                if (keptByReadingAnchor && forwardItem != null) {
                    keepTappedRowForLongMessageRef.value(messageId, forwardItem.offset, expanding)
                } else if (ownsViewport && forwardItem != null && rawItem != null) {
                    val plan =
                        raftLongMessageToggleScrollPlan(
                            reverseLayout = currentReverseLayout,
                            expanding = expanding,
                            forwardIndex = listItemIndex,
                            totalItemsCount = rawCount,
                            itemTopBefore = forwardItem.offset,
                            rawItemOffsetBefore = rawItem.offset,
                            heightDelta = heightDelta
                        )
                    plan.rawScrollRequest?.let { request ->
                        listState.raw.requestScrollToItem(request.rawIndex, request.scrollOffset)
                        listState.noteRawViewportWrite(ThreadViewportOwnerTag.LongMessageToggle)
                    }
                    latestDispatchViewportEventState.value(
                        LazyViewportEvent.Anchor(
                            target = LazyViewportAnchorTarget.Message(messageId),
                            offset = plan.desiredTop,
                            layoutGeneration = currentLayoutGeneration,
                            fallback = LazyViewportAnchorFallback.Free
                        )
                    )
                }
                if (expanding && forwardItem != null && !listState.isScrollInProgress) {
                    // The opened text starts where the "Show more" control was (the clipped body's end).
                    expandRevealOwner.request(
                        firstMessageId = messageId,
                        controlTopInRow = (forwardItem.size - latestLongMessageToggleRowPxState.value).coerceAtLeast(0),
                        rowSizeBefore = forwardItem.size,
                        userScrollGeneration = userScrollGeneration.value,
                    )
                } else if (!expanding) {
                    expandRevealOwner.cancel()
                }
                latestDiagnosticsLoggerState.value(
                    "thread_long_message_toggle messageId=${messageId.take(8)} expanded=$expanding " +
                        "delta=$heightDelta anchored=$ownsViewport reverse=$currentReverseLayout"
                )
            }
        }
    val handleCodeBlockExpand: (String, Int, Boolean, Int) -> Unit =
        remember(
            threadInstanceKey,
            timelinePlacementTracker,
            listState,
            viewportControllerMutableState,
            viewportLayoutGenerationState,
            toggleLongMessage,
        ) {
            { messageId, listItemIndex, outerWasCollapsed, heightGrowPx ->
                handleThreadCodeBlockExpand(
                    messageId = messageId,
                    listItemIndex = listItemIndex,
                    outerWasCollapsed = outerWasCollapsed,
                    heightGrowPx = heightGrowPx,
                    reverseLayout = latestReverseLayoutState.value,
                    listState = listState,
                    timelinePlacementTracker = timelinePlacementTracker,
                    viewportLayoutGeneration = viewportLayoutGenerationState.value,
                    keepTappedRow = keepTappedRowForLongMessageRef.value,
                    dispatchViewportEvent = latestDispatchViewportEventState.value,
                    toggleLongMessage = toggleLongMessage,
                    diagnosticsLogger = latestDiagnosticsLoggerState.value,
                )
            }
        }
    val handleCodeBlockCollapse: (String, Int, Float?, Int) -> Unit =
        remember(
            threadInstanceKey,
            timelinePlacementTracker,
            longMessageCollapseController,
            listState,
            viewportControllerMutableState,
            viewportLayoutGenerationState,
            expandRevealOwner,
        ) {
            { messageId, listItemIndex, codeBlockTopInWindowPx, heightShrinkPx ->
                handleThreadCodeBlockCollapse(
                    messageId = messageId,
                    listItemIndex = listItemIndex,
                    codeBlockTopInWindowPx = codeBlockTopInWindowPx,
                    heightShrinkPx = heightShrinkPx,
                    reverseLayout = latestReverseLayoutState.value,
                    controller = longMessageCollapseController,
                    listState = listState,
                    timelinePlacementTracker = timelinePlacementTracker,
                    viewportIntent = viewportControllerMutableState.value.intent,
                    viewportLayoutGeneration = viewportLayoutGenerationState.value,
                    expandRevealOwner = expandRevealOwner,
                    keepTappedRow = keepTappedRowForLongMessageRef.value,
                    dispatchViewportEvent = latestDispatchViewportEventState.value,
                    diagnosticsLogger = latestDiagnosticsLoggerState.value,
                )
            }
        }

    // Jump pills (ThreadJumpPills.kt). Page-local viewport state, like the back-to-bottom guard.
    val newMessagesBelowState = remember(threadInstanceKey) { mutableStateOf(ThreadNewMessagesBelow()) }
    var unreadThreadJumpDismissedAtCount by remember(threadInstanceKey) { mutableStateOf<Int?>(null) }
    var visibleMessageIndexes by remember(threadInstanceKey) { mutableStateOf<IntRange?>(null) }
    val jumpParentCandidates =
        remember(renderPayload.messages, replyMetadataByParentId) {
            threadJumpParentCandidates(renderPayload.messages, replyMetadataByParentId)
        }
    val unreadThreadIds =
        remember(jumpInputs, jumpParentCandidates) {
            if (!jumpInputs.unreadThreadPillEnabled) {
                emptySet()
            } else {
                threadConversationUnreadThreadIds(
                    channelId = jumpInputs.channelId.orEmpty(),
                    homeFollowedThreadUnread = jumpInputs.homeFollowedThreadUnread,
                    loadedMessages = jumpParentCandidates,
                )
            }
        }
    // Web useMessagePlacement: which loaded messages are in view. Tracked only while the channel
    // has unread threads; the range changes only when a row crosses the viewport edge.
    val trackVisibleMessages = unreadThreadIds.isNotEmpty()
    LaunchedEffect(threadInstanceKey, trackVisibleMessages, renderPayload.messages.size, renderPayload.firstMessageListItemIndex()) {
        if (!trackVisibleMessages) {
            if (visibleMessageIndexes != null) visibleMessageIndexes = null
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = listState.layoutInfo
            threadVisibleMessageIndexRange(
                rows = info.visibleItemsInfo.map { item -> ThreadJumpVisibleRow(item.index, item.offset, item.size) },
                viewportStart = info.viewportStartOffset,
                viewportEnd = info.viewportEndOffset,
                firstMessageListItemIndex = renderPayload.firstMessageListItemIndex(),
                messageCount = renderPayload.messages.size,
            )
        }
            .distinctUntilChanged()
            .collect { range -> if (range != visibleMessageIndexes) visibleMessageIndexes = range }
    }
    val backToBottomInteractionGuardActiveState = remember(threadInstanceKey) {
        mutableStateOf(false)
    }
    // Back to Bottom is loading the newest messages (the loaded window ends before them): the
    // button shows it (raft-ui busy pill) until they land or the load fails.
    val backToBottomLoadingState = remember(threadInstanceKey) { mutableStateOf(false) }
    val latestLocalSendBottomAnchorActiveKeyState = remember(threadInstanceKey) { mutableStateOf<String?>(null) }
    var latestLocalSendBottomAnchorActiveKey by latestLocalSendBottomAnchorActiveKeyState
    val latestLocalSendBottomAnchorStartUserScrollGenerationState = remember(threadInstanceKey) { mutableStateOf(0) }
    // Reading anchor (artin #proj-mobile #201, ThreadReadingAnchorKeeper.kt): while the reader is
    // not following the latest row, a visible row that changes height in place (Saved marker,
    // reactions, edits, cards and images resolving) no longer moves the row being read. The one
    // owner of that case; it runs after each layout pass, before the frame is drawn.
    val readingAnchorOwner = remember(listState) { ThreadReadingAnchorOwner(listState, coroutineScope) }
    val readingAnchorPayloadState = rememberUpdatedState(renderPayload)
    // Isolate LocalRaftStackPageLeaving inside a leaf composable so starting a pop slide never
    // recomposes the full ThreadMessagesListContent scope.
    val stackPageLeavingRef = remember(threadInstanceKey) { ThreadMutableBooleanRef(false) }
    ThreadPageLeavingTracker(stackPageLeavingRef)
    val readingAnchorPlacementSettledState =
        rememberUpdatedState(initialBottomAnchorReady && !shareSelectionCaptureActive && !adaptiveAnchorRestoreInFlight)
    val keepReadingAnchorAfterLayout: () -> Unit =
        remember(readingAnchorOwner) {
            {
                readingAnchorOwner.afterLayout(
                    owns = {
                        threadReadingAnchorOwns(
                            reverseLayout = listState.reverse,
                            followingLatest = viewportControllerState.intent == LazyViewportIntent.FollowingLatest,
                            scrollInProgress = listState.isScrollInProgress,
                            ownerLive = !listState.isRetired && !stackPageLeavingRef.value,
                            placementSettled = readingAnchorPlacementSettledState.value,
                            listScrollable = listState.canScrollForward || listState.canScrollBackward,
                        )
                    },
                    preferredMessageId = {
                        ((viewportControllerState.intent as? LazyViewportIntent.Anchored)?.target as? LazyViewportAnchorTarget.Message)
                            ?.messageId
                    },
                    messageIdAt = { index -> readingAnchorPayloadState.value.threadMessageIdAtListItemIndex(index) },
                )
            }
        }
    // The row whose control the user just tapped becomes the reading anchor (the API the long-message
    // expand/reveal path and any other in-place row action call): the viewport controller is
    // anchored on its current top, so the keeper and the controller's HeightChange replay agree.
    val keepReadingAnchorFor: (String) -> Unit =
        remember(readingAnchorOwner, timelinePlacementTracker) {
            { messageId ->
                timelinePlacementTracker.clear()
                val index = readingAnchorPayloadState.value.threadMessageListItemIndex(messageId)
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                if (
                    item != null &&
                    listState.reverse &&
                    !listState.isScrollInProgress &&
                    viewportControllerState.intent != LazyViewportIntent.FollowingLatest
                ) {
                    readingAnchorOwner.keeper.anchorOn(messageId)
                    dispatchViewportEvent(
                        LazyViewportEvent.Anchor(
                            target = LazyViewportAnchorTarget.Message(messageId),
                            offset = item.offset,
                            layoutGeneration = viewportLayoutGeneration,
                            fallback = LazyViewportAnchorFallback.Free
                        )
                    )
                }
            }
        }
    // #proj-mobile:#601: the open gap hold (ThreadOpenGapHold.kt). Created with the list instance, which
    // is composed when the page is pushed, so its bound runs from the open and overlaps the push slide.
    val gapHoldServerId =
        (LocalThreadViewerServerId.current ?: adaptiveStoreScope.initialServerId)?.trim()?.takeIf { it.isNotEmpty() }
    val gapHold =
        remember(threadInstanceKey) {
            ThreadOpenGapHold(
                enabled =
                    adaptiveSharedStores.serverFeatureFlags.isThreadOpenGapHoldEnabled(
                        gapHoldServerId?.let { build.raft.app.model.ServerId(it) }
                    ),
                openedAtMs = ThreadOpenClock.nowMs(),
            )
        }
    val latestOnThreadEventState = rememberUpdatedState(onThreadEvent)
    // Row actions that change the tapped row in place keep that row as the reading anchor.
    val onThreadEventKeepingAnchor =
        remember(keepReadingAnchorFor) {
            ThreadEventHandler { action, itemId, attachmentId, tab, markdownActionId, threadChannelId ->
                if (itemId != null && action in ThreadReadingAnchorRowActions) keepReadingAnchorFor(itemId)
                latestOnThreadEventState.value.invoke(action, itemId, attachmentId, tab, markdownActionId, threadChannelId)
            }
        }
    // A4 adoption (task #18): the viewport anchor provider is registered here — the only
    // place listState/timelineSlice/userScrollGeneration coexist. The page-level initiator
    // calls it under the request fence; a null holder (embedded detail child, or A4 gate
    // off upstream) leaves this a no-op.
    val adaptiveInitiationCaptureHolder = LocalThreadAdaptiveInitiationCapture.current
    // timelineSlice recomposes per frame; the provider must always see the latest slice.
    val latestTimelineSlice by rememberUpdatedState(timelineSlice)
    DisposableEffect(adaptiveInitiationCaptureHolder, threadInstanceKey) {
        val holder = adaptiveInitiationCaptureHolder
        if (holder != null) {
            holder.captureAnchor = anchor@{ requestId ->
                val first =
                    listState.threadFirstVisibleMessageAnchor(
                        timelineSlice = latestTimelineSlice,
                        userScrollGeneration = userScrollGeneration.value,
                    ) ?: return@anchor null
                // atLatest must reflect the viewport's settled intent, not instantaneous
                // geometry: during a resize/rotation frame `canScrollForward` can read
                // transiently in EITHER direction — true while FollowingLatest at bottom
                // (Jony r19 atLatest miss), or false while Anchored mid-list (which would
                // wrongly upgrade a mid anchor to follow-latest). The controller intent is
                // the only stable signal for both directions.
                val atLatest =
                    viewportControllerState.intent is LazyViewportIntent.FollowingLatest
                SharedAdaptiveScrollAnchor(
                    requestId = requestId,
                    messageId = first.messageId,
                    messageOffsetPx = first.offset,
                    fallbackIndex = listState.firstVisibleItemIndex,
                    atLatest = atLatest,
                    capturedAtMillis = defaultNowMillis(),
                )
            }
        }
        onDispose {
            if (holder != null) holder.captureAnchor = null
        }
    }
    val lastComposerKeyboardInsetDpState =
        remember(threadInstanceKey) {
            mutableStateOf(Snapshot.withoutReadObservation { liveComposerKeyboardInsetDpState.value })
        }
    val lastThreadViewportHeightDpState =
        remember(threadInstanceKey) {
            mutableStateOf(Snapshot.withoutReadObservation { measuredThreadViewportHeightDpState.value })
        }
    val pendingComposerLayoutBottomAnchorState = remember(threadInstanceKey) { mutableStateOf(false) }
    val composerLayoutViewportRetryGenerationState = remember(threadInstanceKey) { mutableStateOf(0L) }
    val pendingKeyboardBottomAnchorState = remember(threadInstanceKey) { mutableStateOf(false) }
    var pendingKeyboardBottomAnchor by pendingKeyboardBottomAnchorState
    val activeFocusedMessageIdState = remember(threadInstanceKey) { mutableStateOf<String?>(null) }
    var activeFocusedMessageId by activeFocusedMessageIdState
    val focusedAnchorState = remember(threadInstanceKey) { ThreadFocusedAnchorState() }
    var consumedFocusedMessageAnchorIdentity by focusedAnchorState::consumedFocusedMessageAnchorIdentity
    var scrollInterruptedFocusedMessageAnchorIdentity by focusedAnchorState::scrollInterruptedFocusedMessageAnchorIdentity
    var focusedAnchorSessionIdentity by focusedAnchorState::focusedAnchorSessionIdentity
    var focusedAnchorSessionElapsedMs by focusedAnchorState::focusedAnchorSessionElapsedMs
    var focusedAnchorSessionReanchors by focusedAnchorState::focusedAnchorSessionReanchors
    var focusedAnchorStartUserScrollGeneration by focusedAnchorState::focusedAnchorStartUserScrollGeneration
    var correctedFocusedOriginIdentity by focusedAnchorState::correctedFocusedOriginIdentity
    var focusedAnchorPlacementState by focusedAnchorState::focusedAnchorPlacementState
    var bottomAnchorFocusedYieldElapsedMs by focusedAnchorState::bottomAnchorFocusedYieldElapsedMs
    val pendingFocusedMessageAnchorIdentityState =
        rememberUpdatedState(
            renderPayload.focusedMessageId
                ?.takeIf { it.isNotBlank() }
                ?.let { messageId ->
                    focusedMessageAnchorIdentity(
                        messageId = messageId,
                        requestNonce = renderPayload.focusedMessageRequestNonce
                    )
                }
        )
    // Cached focused open pre-first-draw placement (#proj-mobile:#258 / 1.30.0 P1-5): align the
    // focused row on a reversed list before Frame 1 draws so the initial paint lands directly on
    // the target (also stays armed when a reply thread paints `originMessage` before cached replies
    // arrive). Reads live snapshot state directly (and user takeover / focus retirement guards) so
    // a user drag or host settlement between recompositions permanently retires the owner.
    val initialFocusedAnchorIdentity =
        remember(threadInstanceKey) {
            renderPayload.focusedMessageId
                ?.takeIf { it.isNotBlank() }
                ?.let { messageId ->
                    focusedMessageAnchorIdentity(
                        messageId = messageId,
                        requestNonce = renderPayload.focusedMessageRequestNonce
                    )
                }
        }
    val initialFocusedPlacementOwner =
        remember(threadInstanceKey, listState) {
            ThreadInitialFocusedPlacementOwner(
                listState = listState,
                scope = coroutineScope,
                armed =
                    shouldArmThreadInitialFocusedPlacement(
                        reverseLayout = reverseLayout,
                        adaptiveAnchorRestoreInFlight = adaptiveAnchorRestoreInFlight,
                        initialFocusedItemIndex = initialFocusedItemIndex,
                        messagesEmpty = renderPayload.messages.isEmpty(),
                        focusedMessageId = renderPayload.focusedMessageId,
                    ),
            )
        }
    val initialFocusedUserNavigationCount = remember(threadInstanceKey, listState) { listState.userNavigationCount }
    val initialFocusedJumpNonceState = rememberUpdatedState(jumpInputs.jumpFocusNonce)
    val initialFocusedShareCaptureState = rememberUpdatedState(shareSelectionCaptureActive)
    val initialFocusedRepliesMinReservePx =
        with(threadDensity) { ThreadRepliesFocusMinBottomReserve.roundToPx() }
    val alignInitialFocusedAfterLayout: () -> Unit =
        remember(
            initialFocusedPlacementOwner,
            initialFocusedUserNavigationCount,
            initialFocusedRepliesMinReservePx,
            imeProgrammaticViewportPolicy,
            timelinePlacementTracker,
        ) {
            {
                initialFocusedPlacementOwner.afterLayout(
                    owns = {
                        !listState.isScrollInProgress &&
                            !listState.isRetired &&
                            !stackPageLeavingRef.value &&
                            !threadImeOpenSuppressesProgrammaticViewport(
                                keyboardInsetDp = liveComposerKeyboardInsetDpState.value,
                                policy = imeProgrammaticViewportPolicy,
                            )
                    },
                    retiredByHost = {
                        initialBottomAnchorReady ||
                            adaptiveAnchorRestoreInFlight ||
                            initialFocusedShareCaptureState.value ||
                            userScrollGeneration.value > 0 ||
                            listState.userNavigationCount != initialFocusedUserNavigationCount ||
                            scrollInterruptedFocusedMessageAnchorIdentity != null ||
                            consumedFocusedMessageAnchorIdentity != null
                    },
                    focusedForwardIndex = { readingAnchorPayloadState.value.focusedMessageListItemIndex() },
                    placement = {
                        threadFocusedAnchorBasePlacement(
                            requestNonce = readingAnchorPayloadState.value.focusedMessageRequestNonce,
                            unreadThreadJumpFocusNonce = initialFocusedJumpNonceState.value,
                        )
                    },
                    minBottomReservePx = initialFocusedRepliesMinReservePx,
                    onPlaced = { placedPlacement ->
                        val targetId = readingAnchorPayloadState.value.focusedMessageId?.takeIf { it.isNotBlank() }
                        if (targetId != null) {
                            val rawInfo = listState.raw.layoutInfo
                            timelinePlacementTracker.place(
                                messageId = targetId,
                                placement = placedPlacement,
                                userScrollGeneration = userScrollGeneration.value,
                                viewportHeightPx = rawInfo.usableViewportHeightPx(),
                                viewportWidthPx = rawInfo.viewportSize.width,
                            )
                        }
                    },
                )
            }
        }
    // Open-path jitter tracing (#proj-mobile:#199): only a sampled open installs the recorder;
    // it reads this list's layout once per frame and never scrolls (ThreadOpenTrace.kt).
    ThreadMessagesListOpenTrace(
        openKey = threadInstanceKey,
        slice = renderPayload,
        messageListKeys = messageListKeys,
        gapHold = gapHold,
        backgroundRefreshing = renderConfig.backgroundRefreshing,
        visibleLoadingPlaceholderCount = unifiedLoadingDecision.visibleLoadingPlaceholderCount,
        listState = listState,
        flags = adaptiveSharedStores.serverFeatureFlags,
        initialServerId = adaptiveStoreScope.initialServerId,
        messageBodyFontSize = messageBodyTextStyle.fontSize.hashCode(),
        log = diagnosticsLogger,
    ) {
        val pendingFocus = pendingFocusedMessageAnchorIdentityState.value
        initialBottomAnchorReady &&
            (
                pendingFocus == null ||
                    pendingFocus == consumedFocusedMessageAnchorIdentity ||
                    pendingFocus == scrollInterruptedFocusedMessageAnchorIdentity
            )
    }
    // Search in this thread (web useThreadSearch): the bar's store reads the whole thread; the page
    // tells it what it holds, and lands on the open match (loading around it when it isn't loaded).
    val threadFind = LocalThreadFindController.current
    val threadFindWindow = remember(renderPayload) { renderPayload.threadFindWindow() }
    LaunchedEffect(threadFind, threadFindWindow) {
        if (threadFind != null && threadFindWindow != null) {
            threadFind.store.dispatch(ThreadFindIntent.Window(threadFindWindow))
        }
    }
    val threadFindState = threadFind?.store?.state?.collectAsState()?.value
    val inlineSearchQuery = threadFindState?.query.orEmpty()
    val activeInlineSearchMatch =
        threadFindState?.activeMessageId?.takeIf { inlineSearchVisible }?.let { messageId ->
            ThreadInlineSearchMatch(messageId, renderPayload.threadMessageListItemIndex(messageId))
        }
    val activeInlineSearchMessageId = activeInlineSearchMatch?.messageId
    // A match the page hasn't loaded: the thread timeline's jump loads around it, once per match.
    var threadFindJumpRequested by remember(threadInstanceKey) { mutableStateOf<String?>(null) }
    LaunchedEffect(activeInlineSearchMatch) {
        val match = activeInlineSearchMatch
        if (match == null || match.listItemIndex >= 0 || match.messageId == renderPayload.originMessage?.id) {
            threadFindJumpRequested = null
            return@LaunchedEffect
        }
        if (threadFindJumpRequested == match.messageId) return@LaunchedEffect
        threadFindJumpRequested = match.messageId
        timelinePlacementTracker.clear()
        listState.noteUserNavigation()
        diagnosticsLogger("thread_find_jump messageId=${match.messageId.take(8)}")
        onThreadEvent(ThreadFindJumpAction, match.messageId, null, null)
    }
    // Adjacent system messages fold into one row (ThreadSystemMessageGroups.kt, web
    // systemMessageGrouping). Render-only: every message keeps its own lazy item, key and index.
    // Groups are closed by default; the open ones are kept while this conversation is shown, by
    // their messages' ids, so a new line joining an open group leaves it open (#proj-mobile:#751).
    val systemMessageFolds =
        remember(renderPayload.messages) {
            threadSystemMessageFolds(renderPayload.messages)
        }
    // Task hand-off cards (web useThreadTimelineRows `handoffTimeline`, botiverse/slock #15631):
    // who held the task before each hand-off, whether it goes back, and whether it is the latest
    // or was returned straight back (`hasNewer` suppresses `latest` on partial windows, #19242).
    val taskHandoffTimelineById =
        remember(renderPayload.messages, renderPayload.canLoadMoreAfter) {
            threadTaskHandoffTimeline(
                messages = renderPayload.messages,
                hasNewer = renderPayload.canLoadMoreAfter,
            )
        }
    val openedSystemMessageIdsState = remember(threadInstanceKey) { mutableStateOf(emptySet<String>()) }
    var openedSystemMessageIds by openedSystemMessageIdsState
    // A jump or a search match on a message folded into a closed group opens the group, so the
    // target is a drawn row (web lands on the group's row). Only state: the focus anchor effect
    // and its growth retries own the scroll. Once per request, so the reader can close it again.
    var openedSystemGroupTargets by remember(threadInstanceKey) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(
        systemMessageFolds,
        renderPayload.focusedMessageId,
        renderPayload.focusedMessageRequestNonce,
        activeInlineSearchMessageId
    ) {
        val targets =
            listOfNotNull(
                renderPayload.focusedMessageId?.let { "focus:$it:${renderPayload.focusedMessageRequestNonce}" to it },
                activeInlineSearchMessageId?.let { "search:$it" to it },
            ).filter { (identity, _) -> identity !in openedSystemGroupTargets }
        val opened = mutableSetOf<String>()
        val openedIds = mutableSetOf<String>()
        for ((identity, messageId) in targets) {
            val group = systemMessageFolds.threadSystemGroupOf(renderPayload.messages, messageId) ?: continue
            opened += identity
            openedIds += group.memberIds
        }
        if (opened.isEmpty()) return@LaunchedEffect
        openedSystemGroupTargets = openedSystemGroupTargets + opened
        openedSystemMessageIds = openedSystemMessageIds + openedIds
    }
    // A user expand/collapse of a laid-out row (artin dm:@artin:#151): the row whose control was
    // tapped becomes the reading anchor (`keepReadingAnchorFor`, ThreadReadingAnchorKeeper.kt), so it
    // keeps its top in the frame its content opens or closes and the change grows/shrinks below it;
    // the controller's HeightChange replay targets the same row. An expand while following the
    // latest row first anchors the controller on the tapped row (expanding is a reading action, as
    // on the web), so the keeper owns it; a collapse there leaves bottom ownership alone.
    val keepTappedRowForToggle: (String, Int, Boolean) -> Unit = { messageId, rowTop, expanding ->
        if (expanding && viewportControllerState.intent == LazyViewportIntent.FollowingLatest) {
            dispatchViewportEvent(
                LazyViewportEvent.Anchor(
                    target = LazyViewportAnchorTarget.Message(messageId),
                    offset = rowTop,
                    layoutGeneration = viewportLayoutGeneration,
                    fallback = LazyViewportAnchorFallback.Free
                )
            )
        }
        keepReadingAnchorFor(messageId)
    }
    keepTappedRowForLongMessageRef.value = keepTappedRowForToggle
    // Direct user action (docs/programmatic-scroll-ownership-contract.md) on the group's summary
    // row: the summary is the reading anchor ([keepTappedRowForToggle]), so the opened/closed rows
    // grow/shrink below it in the frame they change. Before, only a controller anchor was set: the
    // reversed list kept the newest row and moved the summary for a frame until the HeightChange
    // replay put it back, and an opened group stayed below the viewport. An opened group that ends
    // below the viewport is now brought into view by [expandRevealOwner].
    // Fences: the summary row is laid out and no scroll is active.
    val toggleSystemMessageGroup: (ThreadSystemMessageFold.Summary) -> Unit = { group ->
        timelinePlacementTracker.clear()
        val summaryMessageId = group.memberIds.first()
        val lastMemberId = group.memberIds.last()
        val expanding = !group.isOpen(openedSystemMessageIds)
        openedSystemMessageIds = openedSystemMessageIds.withSystemGroupOpen(group.memberIds, expanding)
        val listItemIndex = renderPayload.threadMessageListItemIndex(summaryMessageId)
        val summaryItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listItemIndex }
        val ownsViewport = listItemIndex >= 0 && summaryItem != null && !listState.isScrollInProgress
        val keepBottomOwnership =
            shouldKeepBottomOwnershipForSystemGroupToggle(
                reverseLayout = reverseLayout,
                canLoadMoreAfter = renderPayload.canLoadMoreAfter,
                canScrollForward = listState.canScrollForward,
                viewportIntent = viewportControllerState.intent,
                lastMemberId = lastMemberId,
                newestMessageId = renderPayload.messages.lastOrNull()?.id,
            )
        if (keepBottomOwnership && ownsViewport) {
            expandRevealOwner.cancel()
            listState.noteUserNavigation()
            if (viewportControllerState.intent != LazyViewportIntent.FollowingLatest) {
                dispatchViewportEvent(LazyViewportEvent.FollowLatest(canOverrideUserDragging = false))
            }
        } else {
            if (ownsViewport && summaryItem != null) {
                listState.noteUserNavigation()
                keepTappedRowForToggle(summaryMessageId, summaryItem.offset, expanding)
            }
            if (expanding && ownsViewport && summaryItem != null) {
                expandRevealOwner.request(
                    firstMessageId = summaryMessageId,
                    lastMessageId = lastMemberId,
                    rowSizeBefore = summaryItem.size,
                    userScrollGeneration = userScrollGeneration.value,
                )
            } else if (!expanding) {
                expandRevealOwner.cancel()
            }
        }
        diagnosticsLogger(
            "thread_system_group_toggle messageId=${summaryMessageId.take(8)} expanded=$expanding " +
                "anchored=$ownsViewport keepBottom=$keepBottomOwnership reverse=$reverseLayout"
        )
    }
    // A row's own disclosure (a system line's details): direct user action, like the group toggle.
    // Fence: the row is laid out, no scroll is active.
    val requestRowExpandReveal: (String) -> Unit = { messageId ->
        timelinePlacementTracker.clear()
        val index = renderPayload.threadMessageListItemIndex(messageId)
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        if (item != null && !listState.isScrollInProgress) {
            listState.noteUserNavigation()
            keepTappedRowForToggle(messageId, item.offset, true)
            expandRevealOwner.request(
                firstMessageId = messageId,
                rowSizeBefore = item.size,
                userScrollGeneration = userScrollGeneration.value,
            )
        }
    }
    // The expand reveal owner (ThreadExpandReveal.kt): after a user expand, the opened content is
    // scrolled into view as far as it fits under the tapped control. It and the reading anchor
    // keeper do not fight: during the reveal a scroll is in progress, and afterwards the scroll
    // position changed, so the keeper re-reads its anchor instead of correcting. Re-anchors keeper
    // and controller on the row where the reveal left it, or hands the list back to following the
    // latest row when the reveal reached the tail (web: an expansion at the bottom keeps the bottom).
    ThreadExpandRevealEffect(
        owner = expandRevealOwner,
        listState = listState,
        instanceKey = threadInstanceKey,
        listItemIndexOf = { messageId -> renderPayload.threadMessageListItemIndex(messageId) },
        userScrollGeneration = { userScrollGeneration.value },
        controllerSettled = { viewportControllerState.pendingCommand == null },
        topMarginPx = with(LocalDensity.current) { ThreadExpandRevealTopMargin.roundToPx() },
    ) { request, outcome ->
        when (outcome) {
            is ThreadExpandRevealOutcome.Revealed -> {
                if (outcome.delta > 0) {
                    if (outcome.atBottom && !renderPayload.canLoadMoreAfter) {
                        dispatchViewportEvent(LazyViewportEvent.FollowLatest(canOverrideUserDragging = false))
                    } else {
                        // The keeper re-read its anchor when the reveal scrolled; this re-anchors
                        // it and the controller on the tapped row at its new top.
                        keepReadingAnchorFor(request.firstMessageId)
                    }
                }
                diagnosticsLogger(
                    "thread_expand_reveal messageId=${request.firstMessageId.take(8)} delta=${outcome.delta} " +
                        "rowTop=${outcome.rowTop} atBottom=${outcome.atBottom}"
                )
            }
            is ThreadExpandRevealOutcome.Skipped ->
                diagnosticsLogger(
                    "thread_expand_reveal messageId=${request.firstMessageId.take(8)} skipped=${outcome.reason}"
                )
        }
    }
    val activeInlineSearchMessage =
        activeInlineSearchMessageId?.let { messageId ->
            renderPayload.originMessage?.takeIf { it.id == messageId }
                ?: renderPayload.messages.firstOrNull { it.id == messageId }
        }
    // The body as shown: the translation when one is displayed (keys the effect), plus the original.
    val activeInlineSearchShownTranslation =
        if (translationStore != null && activeInlineSearchMessage != null) {
            resolveThreadMessageTranslationUi(activeInlineSearchMessage, translationState)?.displayBody
        } else {
            null
        }
    LaunchedEffect(
        longMessageCollapseController,
        activeInlineSearchMessage?.id,
        activeInlineSearchMessage?.body,
        activeInlineSearchShownTranslation,
        inlineSearchQuery
    ) {
        val message = activeInlineSearchMessage ?: return@LaunchedEffect
        val shownTranslation = activeInlineSearchShownTranslation
        // Search matches are per message; a hit in the body may sit in the clipped part.
        if (listOfNotNull(message.body, shownTranslation).any { body -> raftLongMessageSearchHitInBody(body, inlineSearchQuery) }) {
            longMessageCollapseController.autoExpand(message.id)
        }
    }
    val latestMessageLayoutKey = remember(
        renderPayload.originStatus,
        renderPayload.canLoadMoreBefore,
        renderPayload.canLoadMoreAfter,
        renderPayload.messages.size,
        renderPayload.messages.lastOrNull()?.id,
        renderPayload.messages.lastOrNull()?.body?.length,
        renderPayload.messages.lastOrNull()?.attachments?.size,
        renderPayload.messages.lastOrNull()?.taskId,
        renderPayload.messages.lastOrNull()?.threadReactionLayoutSignature()
    ) {
        renderPayload.latestMessageLayoutKey()
    }
    val latestLocalSendBottomAnchorKey = remember(
        renderPayload.messages.size,
        renderPayload.messages.lastOrNull()?.id,
        renderPayload.messages.lastOrNull()?.deliveryState,
        renderPayload.messages.lastOrNull()?.body?.length,
        renderPayload.messages.lastOrNull()?.attachments?.size,
        renderPayload.messages.lastOrNull()?.pendingSendContext?.attachmentIds?.size
    ) {
        renderPayload.latestLocalSendBottomAnchorKey()
    }
    val revealLatestLocalSendBeforeInitialAnchor =
        shouldRevealLatestLocalSendBeforeInitialBottomAnchor(
            initialBottomAnchorReady = initialBottomAnchorReady,
            latestLocalSendBottomAnchorKey = latestLocalSendBottomAnchorKey,
            latestItemIndex = latestItemIndex,
            messageCount = renderPayload.messages.size
        )
    val markdownTimelineSignature =
        timelineSlice.initialMarkdownPreparseCandidateSignature(contentExtrasVisible)
    val initialMarkdownPreparsePlan =
        remember(
            markdownTimelineSignature,
            focusedMessageTargetSignature,
            contentExtrasVisible
        ) {
            renderPayload.threadInitialMarkdownPreparsePlan(
                contentExtrasVisible = contentExtrasVisible
            )
        }
    val textAutospace = LocalRaftTextAutospace.current
    ThreadAfterMotionEffect(
        threadInstanceKey,
        initialMarkdownPreparsePlan.key,
        focusedMessageTargetSignature,
        initialBottomAnchorReady,
        textAutospace
    ) {
        if (initialMarkdownPreparsePlan.key.isEmpty()) {
            diagnosticsLogger(
                "thread_markdown_preparse_plan scope=priority_anchor result=empty " +
                    "messages=${renderPayload.messages.size} extrasVisible=$contentExtrasVisible"
            )
            return@ThreadAfterMotionEffect
        }
        if (!initialBottomAnchorReady) {
            diagnosticsLogger(
                "thread_markdown_preparse_plan scope=priority_anchor result=awaiting_viewport " +
                    "messages=${renderPayload.messages.size}"
            )
            return@ThreadAfterMotionEffect
        }
        if (initialMarkdownPreparsePlan.priorityCandidates.isEmpty()) {
            return@ThreadAfterMotionEffect
        }
        val startedAt = TimeSource.Monotonic.markNow()
        val result =
            prepareRaftMarkdownFullRendererBodies(
                bodies = initialMarkdownPreparsePlan.priorityCandidates.map { candidate -> candidate.body },
                maxBodies = initialMarkdownPreparsePlan.priorityCandidates.size,
                autospace = textAutospace,
            )
        diagnosticsLogger(
            "thread_markdown_preparse scope=priority_anchor " +
                "bodyCandidates=${initialMarkdownPreparsePlan.priorityCandidates.size} " +
                "parserCandidates=${result.requestedCount} parsed=${result.parsedCount} " +
                "scheduled=${result.scheduledCount} cacheHit=${result.cacheHitCount} " +
                "messages=${renderPayload.messages.size} " +
                "focused=${renderPayload.focusedMessageId?.isNotBlank() == true} " +
                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
        )
    }
    // The tag context the message rows render with, so the documents warmed below carry the rows'
    // exact cache keys (a context change simply misses and the row builds it, never stale).
    val markdownDocumentWarmContext =
        remember(highlightedMentions, isMarkdownTagValid, resolveMarkdownTagLabel) {
            RaftMarkdownDocumentWarmContext(
                highlightedMentions = highlightedMentions,
                isTagValid = isMarkdownTagValid,
                resolveTagLabel = resolveMarkdownTagLabel
            )
        }
    val currentMarkdownDocumentWarmContext by rememberUpdatedState(markdownDocumentWarmContext)
    // A task hand-off card's reason draws refs, @mentions and links like a message body (web #15339).
    val currentOnOpenMarkdownTag by rememberUpdatedState(onOpenMarkdownTag)
    val currentOnOpenMarkdownUrl by rememberUpdatedState(onOpenMarkdownUrl)
    val handoffReasonMarkdown =
        remember(highlightedMentions, isMarkdownTagValid, resolveMarkdownTagLabel) {
            ThreadTaskHandoffReasonMarkdown(
                highlightedMentions = highlightedMentions,
                isTagValid = isMarkdownTagValid,
                resolveTagLabel = resolveMarkdownTagLabel,
                onOpenTag = { tag, actionId -> currentOnOpenMarkdownTag(tag, actionId) },
                onOpenUrl = { url -> currentOnOpenMarkdownUrl(url) },
            )
        }
    ThreadAfterMotionEffect(
        threadInstanceKey,
        markdownTimelineSignature,
        contentExtrasVisible,
        lazyItemCount,
        threadLazyWindowConsumerCounts,
        textAutospace
    ) {
        if (!contentExtrasVisible || markdownTimelineSignature.isEmpty()) {
            return@ThreadAfterMotionEffect
        }
        // Per scroll frame only the visible index range is read and compared; the candidate
        // list and its joined key are built only when that range changes.
        snapshotFlow {
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            if (visibleItems.isEmpty()) {
                null
            } else {
                visibleItems.minOf { item -> item.index } to visibleItems.maxOf { item -> item.index }
            }
        }
            .distinctUntilChanged()
            .map { visibleRange ->
                if (visibleRange == null) {
                    emptyThreadMarkdownVisiblePreparsePlan()
                } else {
                    val (firstVisibleItemIndex, lastVisibleItemIndex) = visibleRange
                    renderPayload.threadVisibleMarkdownPreparsePlan(
                        firstVisibleItemIndex = firstVisibleItemIndex,
                        lastVisibleItemIndex = lastVisibleItemIndex,
                        overscanItems = threadLazyWindowConsumerCounts.markdownPreparseOverscanItems,
                        prewarmBeforeItems = lastVisibleItemIndex - firstVisibleItemIndex + 1,
                        contentExtrasVisible = contentExtrasVisible
                    )
                }
            }
            .distinctUntilChanged()
            .collect { visiblePreparsePlan ->
                if (visiblePreparsePlan.key.isEmpty()) {
                    return@collect
                }
                val startedAt = TimeSource.Monotonic.markNow()
                val result =
                    prepareRaftMarkdownFullRendererBodies(
                        bodies = visiblePreparsePlan.candidates.map { candidate -> candidate.body },
                        maxBodies = visiblePreparsePlan.candidates.size,
                        autospace = textAutospace,
                    )
                // Off the main thread (Dispatchers.Default): build the rows' rich-text documents
                // so a tall row entering the viewport only looks them up.
                val documents =
                    warmRaftMarkdownRichTextDocuments(
                        requests =
                            visiblePreparsePlan.candidates.mapNotNull { candidate ->
                                candidate.inlineContentScope?.let { scope ->
                                    RaftMarkdownDocumentWarmRequest(
                                        body = candidate.body,
                                        inlineContentScope = scope,
                                        externalMentionSpans = candidate.externalMentionSpans,
                                    )
                                }
                            },
                        context = currentMarkdownDocumentWarmContext
                    )
                diagnosticsLogger(
                    "thread_markdown_preparse scope=visible_overscan " +
                        "bodyCandidates=${visiblePreparsePlan.candidates.size} " +
                        "parserCandidates=${result.requestedCount} parsed=${result.parsedCount} " +
                        "scheduled=${result.scheduledCount} cacheHit=${result.cacheHitCount} " +
                        "documentsBuilt=${documents.builtCount} documentsCached=${documents.cacheHitCount} " +
                        "messages=${renderPayload.messages.size} " +
                        "overscan=${threadLazyWindowConsumerCounts.markdownPreparseOverscanItems} " +
                        "prewarmBefore=${visiblePreparsePlan.prewarmBeforeItems} " +
                        "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                )
            }
    }
    val initialBottomAnchorPending =
        !initialBottomAnchorReady && latestItemIndex >= 0 &&
            !revealLatestLocalSendBeforeInitialAnchor &&
            !adaptiveAnchorRestoreInFlight
    if (initialBottomAnchorPending) {
        LaunchedEffect(
            threadInstanceKey,
            renderPayload.status,
            renderPayload.messages.size,
            renderConfig.backgroundRefreshing,
            initialBottomAnchorReady,
            latestItemIndex,
            revealLatestLocalSendBeforeInitialAnchor,
        ) {
            diagnosticsLogger(
                "thread_messages_visible_state instance=$threadInstanceKey " +
                    "status=${renderPayload.status} messages=${renderPayload.messages.size} " +
                    "backgroundRefreshing=${renderConfig.backgroundRefreshing} " +
                    "originStatus=${renderPayload.originStatus} latestItemIndex=$latestItemIndex " +
                    "initialBottomAnchorReady=$initialBottomAnchorReady " +
                    "revealLatestLocalSendBeforeInitialAnchor=$revealLatestLocalSendBeforeInitialAnchor " +
                    "branch=initial_bottom_anchor_pending"
            )
        }
    }
    // Wait until the initial push slide settles before signaling FirstContentReady so background
    // member hydration and SharedForegroundLoadGate release do not contend with the ~300ms push
    // animation. Cached content and ready secondary timeline patches paint immediately.
    val taskHeadEmptyReady = showTaskHeadRowItem && renderPayload.messages.isEmpty()
    ThreadAfterMotionEffect(
        threadInstanceKey,
        latestItemIndex,
        initialBottomAnchorReady,
        revealLatestLocalSendBeforeInitialAnchor,
        taskHeadEmptyReady,
    ) {
        if (initialBottomAnchorReady || latestItemIndex < 0 || revealLatestLocalSendBeforeInitialAnchor || taskHeadEmptyReady) {
            onThreadContentReady()
        }
    }
    val currentPayloadState = rememberUpdatedState(renderPayload)
    val currentLatestItemIndexState = rememberUpdatedState(latestItemIndex)
    val currentThreadInstanceKeyState = rememberUpdatedState(threadInstanceKey)
    val currentViewportControllerState = rememberUpdatedState(viewportControllerState)
    val currentViewportLayoutGenerationState = rememberUpdatedState(viewportLayoutGeneration)
    val recordMessageItemHeight: (String, Int) -> Unit = { messageId, height ->
        val previousHeight = longMessageItemHeights.put(messageId, height)
        if (previousHeight != null && previousHeight != height) {
            viewportLayoutGeneration += 1L
            val activeIntent = currentViewportControllerState.value.intent
            val atRenderedBottom =
                listState.isLatestItemAtRenderedBottom(
                    latestItemIndex = currentLatestItemIndexState.value,
                    allowSparseTopFit = currentSparseTopAnchoredState.value,
                )
            val readingAnchorOwns =
                threadReadingAnchorOwns(
                    reverseLayout = listState.reverse,
                    followingLatest = activeIntent == LazyViewportIntent.FollowingLatest,
                    scrollInProgress = listState.isScrollInProgress,
                    ownerLive = !listState.isRetired && !stackPageLeavingRef.value,
                    placementSettled = readingAnchorPlacementSettledState.value,
                    listScrollable = listState.canScrollForward || listState.canScrollBackward,
                )
            val readingAnchorHoldsTarget =
                if (!readingAnchorOwns) {
                    false
                } else {
                    val targetIndex =
                        when (activeIntent) {
                            LazyViewportIntent.PinnedTop -> 0
                            is LazyViewportIntent.Anchored -> {
                                val targetMessageId = (activeIntent.target as? LazyViewportAnchorTarget.Message)?.messageId
                                if (targetMessageId != null) {
                                    currentPayloadState.value.threadMessageListItemIndex(targetMessageId)
                                } else {
                                    -1
                                }
                            }
                            else -> -1
                        }
                    val targetKey =
                        if (targetIndex >= 0) {
                            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.key
                        } else {
                            null
                        }
                    targetKey != null &&
                        readingAnchorOwner.canHoldTarget(targetKey) { index ->
                            readingAnchorPayloadState.value.threadMessageIdAtListItemIndex(index)
                        }
                }
            if (
                shouldDispatchMessageItemHeightChange(
                    reverseLayout = listState.reverse,
                    intent = activeIntent,
                    atRenderedBottom = atRenderedBottom,
                    readingAnchorOwns = readingAnchorOwns,
                    readingAnchorHoldsTarget = readingAnchorHoldsTarget,
                )
            ) {
                dispatchViewportEvent(
                    LazyViewportEvent.ContentMutated(LazyViewportMutation.HeightChange)
                )
            }
        }
    }
    val previousViewportMessageIdsState = remember(threadInstanceKey) {
        mutableStateOf(renderPayload.messages.map { message -> message.id })
    }
    var previousViewportMessageIds by previousViewportMessageIdsState
    val previousViewportLocalSendIdsState = remember(threadInstanceKey) {
        mutableStateOf(renderPayload.messages.localSendIds())
    }
    ThreadMessagesListViewportCommandEffects(
        threadInstanceKey = threadInstanceKey,
        renderPayload = renderPayload,
        renderConfig = renderConfig,
        listState = listState,
        messageIndexSignature = messageIndexSignature,
        threadDensity = threadDensity,
        currentPayloadState = currentPayloadState,
        currentLatestItemIndexState = currentLatestItemIndexState,
        currentViewportControllerState = currentViewportControllerState,
        currentViewportLayoutGenerationState = currentViewportLayoutGenerationState,
        pendingFocusedMessageAnchorIdentityState = pendingFocusedMessageAnchorIdentityState,
        dispatchViewportEvent = dispatchViewportEvent,
        diagnosticsLogger = diagnosticsLogger,
        allowBottomAutoAnchorState = allowBottomAutoAnchorState,
        viewportControllerMutableState = viewportControllerMutableState,
        viewportLayoutGenerationState = viewportLayoutGenerationState,
        previousViewportMessageIdsState = previousViewportMessageIdsState,
        previousViewportLocalSendIdsState = previousViewportLocalSendIdsState,
        focusedAnchorState = focusedAnchorState,
    )
    val headerScrollToTopRequestFence =
        remember(threadInstanceKey) { AppShellScrollToTopRequestFence(headerScrollToTopRequest) }
    val outlineOriginJumpRequestState = remember(threadInstanceKey) { mutableStateOf(0) }
    val outlineOriginJumpConsumedState = remember(threadInstanceKey) { mutableStateOf(0) }
    ThreadMessagesListJumpEffects(
        threadInstanceKey = threadInstanceKey,
        renderPayload = renderPayload,
        listState = listState,
        lazyItemCount = lazyItemCount,
        messageIndexSignature = messageIndexSignature,
        headerScrollToTopRequest = headerScrollToTopRequest,
        headerScrollToTopRequestFence = headerScrollToTopRequestFence,
        shareSelectionCaptureActive = shareSelectionCaptureActive,
        shareSelectionCaptureAnchorMessageId = shareSelectionCaptureAnchorMessageId,
        shareSelectionCaptureAnchorBeforeTarget = shareSelectionCaptureAnchorBeforeTarget,
        shareSelectionCaptureScrollOffsetPx = shareSelectionCaptureScrollOffsetPx,
        selectedShareMessageIds = selectedShareMessageIds,
        userScrollGeneration = userScrollGeneration,
        pendingFocusedMessageAnchorIdentityState = pendingFocusedMessageAnchorIdentityState,
        dispatchViewportEvent = dispatchViewportEvent,
        awaitViewportCommandSettlement = { commandId -> awaitViewportCommandSettlement(commandId) },
        onThreadEvent = onThreadEvent,
        onShareSelectionBounds = onShareSelectionBounds,
        diagnosticsLogger = diagnosticsLogger,
        allowBottomAutoAnchorState = allowBottomAutoAnchorState,
        initialBottomAnchorReadyState = initialBottomAnchorReadyState,
        viewportControllerMutableState = viewportControllerMutableState,
        viewportLayoutGenerationState = viewportLayoutGenerationState,
        latestLocalSendBottomAnchorActiveKeyState = latestLocalSendBottomAnchorActiveKeyState,
        activeFocusedMessageIdState = activeFocusedMessageIdState,
        pendingKeyboardBottomAnchorState = pendingKeyboardBottomAnchorState,
        outlineOriginJumpRequestState = outlineOriginJumpRequestState,
        outlineOriginJumpConsumedState = outlineOriginJumpConsumedState,
        focusedAnchorState = focusedAnchorState,
    )
    val pendingOlderPageAnchorState = remember(threadInstanceKey) { mutableStateOf<ThreadVisibleMessageAnchor?>(null) }
    val previousOlderMessagesStatusState = remember(threadInstanceKey) { mutableStateOf(renderPayload.olderMessagesStatus) }
    val olderPageCycleActiveState = remember(threadInstanceKey) { mutableStateOf(false) }
    val olderPageSettledUserScrollGenerationState = remember(threadInstanceKey) { mutableStateOf(0) }
    val newerGestureDemandTracker =
        remember(threadInstanceKey) { ThreadNewerGestureDemandTracker() }
    var newerPointerGestureActive by remember(threadInstanceKey) { mutableStateOf(false) }
    val lastSettledNewerDemandGenerationState = remember(threadInstanceKey) { mutableStateOf(0) }
    var lastSettledNewerDemandGeneration by lastSettledNewerDemandGenerationState
    var nextNewerPageCycleId by remember(threadInstanceKey) { mutableStateOf(0L) }
    var newerPageCycle by remember(threadInstanceKey) { mutableStateOf<ThreadNewerPageCycle?>(null) }
    val newerPageCycleActive = newerPageCycle != null
    suspend fun settleNewerPageCycle(
        cycleId: Long,
        outcome: ThreadNewerPageLoadOutcome
    ) {
        val cycle = newerPageCycle?.takeIf { active -> active.id == cycleId } ?: return
        if (!shouldSettleThreadNewerPageCycle(
                cycleThreadInstanceKey = cycle.threadInstanceKey,
                currentThreadInstanceKey = currentThreadInstanceKeyState.value,
                cycleId = cycleId,
                activeCycleId = newerPageCycle?.id
            )
        ) {
            diagnosticsLogger(
                "thread_newer_page_cycle result=skipped_stale_route " +
                    "cycleInstance=${cycle.threadInstanceKey} " +
                    "currentInstance=${currentThreadInstanceKeyState.value} cycleId=$cycleId"
            )
            return
        }
        allowBottomAutoAnchor = false
        withFrameNanos { }
        if (!shouldSettleThreadNewerPageCycle(
                cycleThreadInstanceKey = cycle.threadInstanceKey,
                currentThreadInstanceKey = currentThreadInstanceKeyState.value,
                cycleId = cycleId,
                activeCycleId = newerPageCycle?.id
            )
        ) {
            return
        }
        if (shouldRestoreThreadNewerViewportAfterSettlement(
                cycleThreadInstanceKey = cycle.threadInstanceKey,
                currentThreadInstanceKey = currentThreadInstanceKeyState.value,
                cycleId = cycleId,
                activeCycleId = newerPageCycle?.id,
                outcome = outcome
            )
        ) {
            val applied = outcome as ThreadNewerPageLoadOutcome.Applied
            diagnosticsLogger(
                "thread_newer_page_settlement result=awaiting_owner cycleId=$cycleId " +
                    "requestEpoch=${cycle.requestViewportEpoch} requestIntent=${cycle.requestViewportIntent} " +
                    "currentEpoch=${currentViewportControllerState.value.epoch} " +
                    "currentIntent=${currentViewportControllerState.value.intent} " +
                    "pointerActive=$newerPointerGestureActive " +
                    "anchor=${cycle.anchor} applied=${applied.addedMessageIds.size}"
            )
            val settlementResult =
                snapshotFlow {
                    val activeCycle = newerPageCycle
                    if (activeCycle == null || !shouldSettleThreadNewerPageCycle(
                            cycleThreadInstanceKey = cycle.threadInstanceKey,
                            currentThreadInstanceKey = currentThreadInstanceKeyState.value,
                            cycleId = cycleId,
                            activeCycleId = activeCycle.id
                        )
                    ) {
                        ThreadNewerViewportSettlementResult.Reject
                    } else {
                        val controller = currentViewportControllerState.value
                        resolveThreadNewerViewportSettlement(
                            requestViewportEpoch = activeCycle.requestViewportEpoch,
                            requestViewportIntent = activeCycle.requestViewportIntent,
                            currentViewportEpoch = controller.epoch,
                            currentViewportIntent = controller.intent,
                            pointerGestureActive =
                                newerPointerGestureActive ||
                                    (activeCycle.anchor?.let { anchor ->
                                        anchor.userScrollGeneration != userScrollGeneration.value
                                    } ?: false),
                            pageProjectionCommitted =
                                applied.addedMessageIds.all(previousViewportMessageIds::contains),
                            requestAnchor =
                                activeCycle.anchor?.messageId?.let { messageId ->
                                    LazyViewportAnchorTarget.Message(messageId)
                                },
                            requestAnchorOffset = activeCycle.anchor?.offset ?: 0
                        )
                    }
                }.first { result -> result != ThreadNewerViewportSettlementResult.Await }
            diagnosticsLogger(
                "thread_newer_page_settlement result=$settlementResult cycleId=$cycleId " +
                    "currentEpoch=${currentViewportControllerState.value.epoch} " +
                    "currentIntent=${currentViewportControllerState.value.intent} " +
                    "activeAnchor=${newerPageCycle?.anchor}"
            )
            if (settlementResult == ThreadNewerViewportSettlementResult.Reject) {
                lastSettledNewerDemandGeneration = newerGestureDemandTracker.generation
                newerPageCycle = null
                return
            }
            val restoreTicket = settlementResult as ThreadNewerViewportSettlementResult.Restore
            listState.awaitThreadMessagesLayoutFrame()
            if (!shouldSettleThreadNewerPageCycle(
                    cycleThreadInstanceKey = cycle.threadInstanceKey,
                    currentThreadInstanceKey = currentThreadInstanceKeyState.value,
                    cycleId = cycleId,
                    activeCycleId = newerPageCycle?.id
                )
            ) {
                return
            }
            viewportLayoutGeneration += 1L
            listState.noteDispatchOwner(ThreadViewportOwnerTag.NewerSettle)
            dispatchViewportEvent(
                LazyViewportEvent.NewerPageSettled(
                    expectedViewportEpoch = restoreTicket.expectedViewportEpoch,
                    expectedViewportIntent = restoreTicket.expectedViewportIntent,
                    requestAnchor = restoreTicket.requestAnchor,
                    requestAnchorOffset = restoreTicket.requestAnchorOffset,
                    layoutGeneration = viewportLayoutGeneration
                )
            )
            val settlementCommandId = viewportControllerState.pendingCommand?.id
            if (settlementCommandId != null) {
                awaitViewportCommandSettlement(settlementCommandId)
            }
        }
        // Consume every newer-directed gesture or wheel scroll observed through this request,
        // including a second gesture while the page was in flight. Only a fresh gesture or
        // wheel scroll after settlement may authorize another page.
        lastSettledNewerDemandGeneration = newerGestureDemandTracker.generation
        newerPageCycle = null
    }
    val requestNewerPage: (String) -> Unit = request@{ event ->
        if (newerPageCycle != null || !renderPayload.canLoadMoreAfter) {
            return@request
        }
        val cycleId = nextNewerPageCycleId + 1L
        nextNewerPageCycleId = cycleId
        val anchor =
            listState.threadFirstVisibleMessageAnchor(
                timelineSlice = renderPayload,
                userScrollGeneration = userScrollGeneration.value
            )
        newerPageCycle =
            ThreadNewerPageCycle(
                id = cycleId,
                threadInstanceKey = threadInstanceKey,
                anchor = anchor,
                requestViewportEpoch = viewportControllerState.epoch,
                requestViewportIntent = viewportControllerState.intent
            )
        allowBottomAutoAnchor = false
        diagnosticsLogger(
            "thread_newer_page_cycle result=requested event=$event " +
                "demandGeneration=${newerGestureDemandTracker.generation} " +
                "viewportIntent=${viewportControllerState.intent} " +
                "viewportEpoch=${viewportControllerState.epoch} anchor=$anchor " +
                "userScrollGeneration=${userScrollGeneration.value}"
        )
        coroutineScope.launch {
            var outcome: ThreadNewerPageLoadOutcome = ThreadNewerPageLoadOutcome.Failed
            try {
                outcome = onLoadNewer()
            } finally {
                settleNewerPageCycle(cycleId, outcome)
            }
        }
    }
    ThreadMessagesListPagingEffects(
        threadInstanceKey = threadInstanceKey,
        renderPayload = renderPayload,
        listState = listState,
        lazyItemCount = lazyItemCount,
        latestItemIndex = latestItemIndex,
        latestMessageListItemIndex = latestMessageListItemIndex,
        viewportMeasurementReady = viewportMeasurementReady,
        threadLazyWindowConsumerCounts = threadLazyWindowConsumerCounts,
        shareSelectionCaptureActive = shareSelectionCaptureActive,
        newerPageCycleActive = newerPageCycleActive,
        agentTypingLineShown = listEndLine.shown,
        bottomSpacerHeightPx = bottomSpacerHeightPx,
        sparseTopAnchored = sparseTopAnchored,
        imeProgrammaticViewportPolicy = imeProgrammaticViewportPolicy,
        firstViewportProbe = firstViewportProbe,
        postFirstFrameBeyondBoundsEnabledRef = postFirstFrameBeyondBoundsEnabledRef,
        stackPageLeavingRef = stackPageLeavingRef,
        userScrollGeneration = userScrollGeneration,
        newerGestureDemandTracker = newerGestureDemandTracker,
        currentSparseTopAnchoredState = currentSparseTopAnchoredState,
        currentViewportControllerState = currentViewportControllerState,
        readingAnchorPlacementSettledState = readingAnchorPlacementSettledState,
        pendingFocusedMessageAnchorIdentityState = pendingFocusedMessageAnchorIdentityState,
        dispatchViewportEvent = dispatchViewportEvent,
        requestNewerPage = requestNewerPage,
        onThreadEvent = onThreadEvent,
        onVisibleReadTailChange = onVisibleReadTailChange,
        onViewportFollowsLatestChange = onViewportFollowsLatestChange,
        diagnosticsLogger = diagnosticsLogger,
        allowBottomAutoAnchorState = allowBottomAutoAnchorState,
        initialBottomAnchorReadyState = initialBottomAnchorReadyState,
        viewportControllerMutableState = viewportControllerMutableState,
        lastSettledNewerDemandGenerationState = lastSettledNewerDemandGenerationState,
        olderPageCycleActiveState = olderPageCycleActiveState,
        olderPageSettledUserScrollGenerationState = olderPageSettledUserScrollGenerationState,
        pendingOlderPageAnchorState = pendingOlderPageAnchorState,
        previousOlderMessagesStatusState = previousOlderMessagesStatusState,
        firstViewportProbeActiveRef = firstViewportProbeActiveRef,
        liveComposerKeyboardInsetDpState = liveComposerKeyboardInsetDpState,
        focusedAnchorState = focusedAnchorState,
    )
    ThreadMessagesListFocusEffects(
        threadInstanceKey = threadInstanceKey,
        renderPayload = renderPayload,
        listState = listState,
        lazyItemCount = lazyItemCount,
        latestItemIndex = latestItemIndex,
        latestLocalSendBottomAnchorKey = latestLocalSendBottomAnchorKey,
        newerPageCycleActive = newerPageCycleActive,
        focusedMessageTargetSignature = focusedMessageTargetSignature,
        initialFocusedAnchorIdentity = initialFocusedAnchorIdentity,
        initialFocusedPlacementOwner = initialFocusedPlacementOwner,
        inlineSearchVisible = inlineSearchVisible,
        activeInlineSearchMatch = activeInlineSearchMatch,
        jumpInputs = jumpInputs,
        imeProgrammaticViewportPolicy = imeProgrammaticViewportPolicy,
        userScrollGeneration = userScrollGeneration,
        currentPayloadState = currentPayloadState,
        currentLatestItemIndexState = currentLatestItemIndexState,
        currentSparseTopAnchoredState = currentSparseTopAnchoredState,
        dispatchViewportEvent = dispatchViewportEvent,
        awaitViewportCommandSettlement = { commandId -> awaitViewportCommandSettlement(commandId) },
        diagnosticsLogger = diagnosticsLogger,
        allowBottomAutoAnchorState = allowBottomAutoAnchorState,
        initialBottomAnchorReadyState = initialBottomAnchorReadyState,
        viewportControllerMutableState = viewportControllerMutableState,
        viewportLayoutGenerationState = viewportLayoutGenerationState,
        latestLocalSendBottomAnchorActiveKeyState = latestLocalSendBottomAnchorActiveKeyState,
        latestLocalSendBottomAnchorStartUserScrollGenerationState = latestLocalSendBottomAnchorStartUserScrollGenerationState,
        activeFocusedMessageIdState = activeFocusedMessageIdState,
        liveComposerKeyboardInsetDpState = liveComposerKeyboardInsetDpState,
        liveBottomAnchorTrailingPaddingPxState = rememberUpdatedState(initialBottomAnchorTrailingPaddingPx),
        focusedAnchorState = focusedAnchorState,
        timelinePlacementTracker = timelinePlacementTracker,
        outlineOriginJumpRequestState = outlineOriginJumpRequestState,
    )
    ThreadTimelinePlacementResizeEffect(
        threadInstanceKey = threadInstanceKey,
        tracker = timelinePlacementTracker,
        listState = listState,
        userScrollGeneration = userScrollGeneration,
        imeProgrammaticViewportPolicy = imeProgrammaticViewportPolicy,
        currentPayloadState = currentPayloadState,
        viewportControllerMutableState = viewportControllerMutableState,
        viewportLayoutGenerationState = viewportLayoutGenerationState,
        liveComposerKeyboardInsetDpState = liveComposerKeyboardInsetDpState,
        olderPageCycleActiveState = olderPageCycleActiveState,
        newerPageCycleActiveState = rememberUpdatedState(newerPageCycleActive),
        shareSelectionCaptureActiveState = rememberUpdatedState(shareSelectionCaptureActive),
        adaptiveAnchorRestoreInFlightState = rememberUpdatedState(adaptiveAnchorRestoreInFlight),
        dispatchViewportEvent = dispatchViewportEvent,
        awaitViewportCommandSettlement = { commandId -> awaitViewportCommandSettlement(commandId) },
        diagnosticsLogger = diagnosticsLogger,
    )
    ThreadMessagesListBottomAnchorEffects(
        threadInstanceKey = threadInstanceKey,
        routeActive = routeActive,
        renderPayload = renderPayload,
        listState = listState,
        reverseLayout = reverseLayout,
        latestItemIndex = latestItemIndex,
        latestMessageListItemIndex = latestMessageListItemIndex,
        latestMessageLayoutKey = latestMessageLayoutKey,
        initialBottomAnchorTargetItemIndex = initialBottomAnchorTargetItemIndex,
        initialBottomAnchorTrailingPaddingPx = initialBottomAnchorTrailingPaddingPx,
        focusedMessageTargetSignature = focusedMessageTargetSignature,
        viewportMeasurementReady = viewportMeasurementReady,
        threadLazyWindowConsumerCounts = threadLazyWindowConsumerCounts,
        shareSelectionCaptureActive = shareSelectionCaptureActive,
        newerPageCycleActive = newerPageCycleActive,
        threadDensity = threadDensity,
        imeProgrammaticViewportPolicy = imeProgrammaticViewportPolicy,
        imeTailDrawProbe = imeTailDrawProbe,
        imeTailPixelProbeRunner = imeTailPixelProbeRunner,
        viewportPixelProbeBounds = viewportPixelProbeBounds,
        postFirstFrameBeyondBoundsEnabledRef = postFirstFrameBeyondBoundsEnabledRef,
        userScrollGeneration = userScrollGeneration,
        currentPayloadState = currentPayloadState,
        currentSparseTopAnchoredState = currentSparseTopAnchoredState,
        currentThreadInstanceKeyState = currentThreadInstanceKeyState,
        currentViewportControllerState = currentViewportControllerState,
        currentViewportLayoutGenerationState = currentViewportLayoutGenerationState,
        pendingFocusedMessageAnchorIdentityState = pendingFocusedMessageAnchorIdentityState,
        dispatchViewportEvent = dispatchViewportEvent,
        awaitViewportCommandSettlement = { commandId -> awaitViewportCommandSettlement(commandId) },
        onComposerLayoutProbe = onComposerLayoutProbe,
        onComposerPixelProbe = onComposerPixelProbe,
        diagnosticsLogger = diagnosticsLogger,
        allowBottomAutoAnchorState = allowBottomAutoAnchorState,
        initialBottomAnchorReadyState = initialBottomAnchorReadyState,
        viewportControllerMutableState = viewportControllerMutableState,
        viewportLayoutGenerationState = viewportLayoutGenerationState,
        liveComposerKeyboardInsetDpState = liveComposerKeyboardInsetDpState,
        adaptiveAnchorRestoreInFlightState = adaptiveAnchorRestoreInFlightState,
        measuredThreadViewportHeightDpState = measuredThreadViewportHeightDpState,
        pendingKeyboardBottomAnchorState = pendingKeyboardBottomAnchorState,
        composerLayoutViewportRetryGenerationState = composerLayoutViewportRetryGenerationState,
        lastComposerKeyboardInsetDpState = lastComposerKeyboardInsetDpState,
        lastThreadViewportHeightDpState = lastThreadViewportHeightDpState,
        pendingComposerLayoutBottomAnchorState = pendingComposerLayoutBottomAnchorState,
        gapHold = gapHold,
        focusedAnchorState = focusedAnchorState,
        holdInitialBottomAnchorForEmptyTaskLoad = holdInitialBottomAnchorForEmptyTaskLoad,
        pinTopForEmptyTaskHead = pinTopForEmptyTaskHead,
    )
    ThreadReactionAtlasProvider {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        val heightDp = with(threadDensity) { size.height.toDp().value }
                        if (measuredThreadViewportHeightDpState.value != heightDp) {
                            measuredThreadViewportHeightDpState.value = heightDp
                        }
                        val widthChanged = size.width != lazyWindowViewportWidthPxState.intValue
                        if (widthChanged) {
                            lazyWindowViewportWidthPxState.intValue = size.width
                        }
                        if (widthChanged || heightDp > lazyWindowViewportHeightDpState.value) {
                            if (lazyWindowViewportHeightDpState.value != heightDp) {
                                lazyWindowViewportHeightDpState.value = heightDp
                            }
                        }
                    }
                    .then(
                        if (imeTailDrawProbe.enabled) {
                            Modifier.onGloballyPositioned { coordinates ->
                                viewportPixelProbeBounds.update(coordinates)
                            }
                        } else {
                            Modifier
                        }
                    )
        ) {
            // Search in this thread's bar (web ThreadSearchBar, the strip under the panel's header)
            // lies over the top of the list, right under the header, out of the list's flow like the
            // offline tip: the list reserves its measured height at its top, so the bar never hides
            // the first rows or the origin card, and a match brought to the top (offset 0, measured
            // after the top padding) lands just under it. The keyboard lifts only the composer.
            val threadFindBarShown = threadFind != null && inlineSearchVisible
            var threadFindBarHeightPx by remember(threadInstanceKey) { mutableIntStateOf(0) }
            val threadFindBarTopInset =
                when {
                    !threadFindBarShown -> 0.dp
                    threadFindBarHeightPx > 0 -> with(LocalDensity.current) { threadFindBarHeightPx.toDp() }
                    else -> ThreadInlineSearchBarTopInset
                }
            if (offlineLastKnownChrome.tipVisible && !shareSelectionCaptureActive) {
                // Absolute overlay, out of the list's flow (artin, task #1125); the list reserves an
                // equal top inset below so the tip never hides the first row when scrolled to the top.
                // Not while "Generate image" captures the list: the export reads the window's pixels.
                // Under the find bar while it is open.
                ThreadOfflineLastKnownTip(
                    modifier =
                        Modifier.align(Alignment.TopCenter)
                            .padding(top = threadFindBarTopInset)
                            .zIndex(ThreadOfflineLastKnownTipZIndex)
                )
            }
            val inPlaceSelectionViewportHost = LocalThreadInPlaceTextSelectionHost.current
            // Task v2 (every width): the head is the list's first row, at the top of the history
            // boundary row (web `mobile-modal`: the parent row over the history boundary), so it
            // moves with the conversation; the top bar summarizes the task while it is out of view.
            if (taskHeadRow != null) {
                LaunchedEffect(taskHeadRow, listState) {
                    snapshotFlow { listState.threadTaskHeadRowInView(taskHeadRow.scrollState.rowHeadHeightPx) }
                        .distinctUntilChanged()
                        .collect { inView -> taskHeadRow.scrollState.updateHeadInView(inView) }
                }
                // No longer a row of this list: the bar does not keep a summary for it (web).
                DisposableEffect(taskHeadRow) { onDispose { taskHeadRow.scrollState.updateHeadInView(true) } }
            }
            // The reader's scroll settled (a finger let go, or a wheel or trackpad stopped): follow the
            // latest row again when it rests at the end, else hold the row being read.
            val settleReaderScroll: suspend (Long) -> Unit = settle@{ settlingEpoch ->
                withFrameNanos { }
                snapshotFlow { listState.isScrollInProgress }
                    .first { inProgress -> !inProgress }
                if (
                    viewportControllerState.epoch != settlingEpoch ||
                    viewportControllerState.intent != LazyViewportIntent.UserDragging
                ) {
                    return@settle
                }
                val anchor =
                    listState.threadFirstVisibleMessageAnchor(
                        timelineSlice = currentPayloadState.value,
                        userScrollGeneration = userScrollGeneration.value
                    )
                newerPageCycle
                    ?.takeIf { cycle ->
                        cycle.requestViewportEpoch == settlingEpoch
                    }
                    ?.let { cycle ->
                        newerPageCycle = cycle.copy(anchor = anchor)
                    }
                // The row being read (top in view), which the reading-anchor
                // keeper and the HeightChange replays then hold in place.
                val readingAnchor =
                    listState.threadReadingAnchorMessage(
                        timelineSlice = currentPayloadState.value,
                        userScrollGeneration = userScrollGeneration.value
                    )
                val settledAtBottom =
                    listState.isLatestItemAtRenderedBottom(
                        latestItemIndex = currentLatestItemIndexState.value,
                        allowSparseTopFit = currentSparseTopAnchoredState.value,
                    )
                dispatchViewportEvent(
                    LazyViewportEvent.PointerSettled(
                        epoch = settlingEpoch,
                        atRenderedBottom = settledAtBottom,
                        anchorMessageId = readingAnchor?.messageId,
                        anchorOffset = readingAnchor?.offset ?: 0,
                        layoutGeneration = viewportLayoutGeneration
                    )
                )
            }
            // A mouse wheel or trackpad scroll is the reader's own, as a finger's drag is (raft-ui
            // 0.115.0 VirtualList, raft-design #1609): it ends following the latest row and drops a
            // Latest command still pending, so a streaming reply that grows while the reader scrolls
            // up does not put them back at the bottom. It settles like a drag let go; scrolled back
            // to the end, the list follows the latest row again.
            val wheelSettleJob = remember(threadInstanceKey) { arrayOfNulls<Job>(1) }
            val onReaderWheelScrollState =
                rememberUpdatedState {
                    dispatchViewportEvent(LazyViewportEvent.PointerDown)
                    val settlingEpoch = viewportControllerState.epoch
                    wheelSettleJob[0]?.cancel()
                    wheelSettleJob[0] =
                        coroutineScope.launch {
                            // The wheel's scroll starts after this event reaches the list.
                            withFrameNanos { }
                            settleReaderScroll(settlingEpoch)
                        }
                }
            val onReaderWheelScroll = remember(threadInstanceKey) { { onReaderWheelScrollState.value() } }
            // Drag the list toward its start to see message times (ThreadMessageTimeReveal.kt): where
            // no tab pager surrounds the list, and not while messages are being selected.
            val timeRevealState = rememberThreadTimeRevealState(threadInstanceKey)
            val timeReveal =
                timeRevealState.takeIf {
                    LocalThreadTimeRevealAvailable.current && !shareSelectionActive && !shareSelectionCaptureActive
                }
            val timeRevealModifier =
                if (timeReveal != null) {
                    Modifier.threadTimeRevealGesture(
                        state = timeReveal,
                        isListScrolling = { listState.isScrollInProgress },
                        selectionShowing = { inPlaceSelectionViewportHost?.selectionShowing == true },
                    )
                } else {
                    Modifier
                }
            // Hoist list-wide display preferences and model-label catalog once per list instead
            // of collecting two StateFlows + launching EnsureServerModelLabelCatalog on every row.
            EnsureServerModelLabelCatalog(memberModelLabelResolver.serverId)
            val hoistedShowAgentModelName = RaftDisplayPreferenceRuntime.observeShowAgentModelName()
            val hoistedShowSenderDescription = RaftDisplayPreferenceRuntime.observeShowSenderDescription()
            val hoistedMessageDisplayPreferences =
                remember(hoistedShowAgentModelName, hoistedShowSenderDescription) {
                    ThreadMessageDisplayPreferences(
                        showAgentModelName = hoistedShowAgentModelName,
                        showSenderDescription = hoistedShowSenderDescription,
                    )
                }
            val hoistedGutterClockWidth = rememberThreadMessageGutterClockWidth()
            val hoistedRowStrings = rememberThreadMessageRowStrings()
            val outlineHostActive =
                renderPayload.replyThreadSurface &&
                    RaftTheme.scale == RaftScale.Wide &&
                    !shareSelectionActive &&
                    !shareSelectionCaptureActive
            val reserveOutlineRail =
                if (outlineHostActive) {
                    val outlineState = LocalThreadOutlineState.current
                    if (outlineState != null) {
                        val outlineListWidth =
                            with(LocalDensity.current) { lazyWindowViewportWidthPxState.intValue.toDp() }
                        if (outlineListWidth > 0.dp) {
                            threadOutlineReserveRailInset(
                                scale = RaftTheme.scale,
                                pointerInput = RaftTheme.pointerInput,
                                listWidth = outlineListWidth,
                                serverItems = outlineState.serverItems,
                                serverLoaded = outlineState.loaded,
                                leadingMessageId = renderPayload.parentMessageId ?: renderPayload.originMessage?.id,
                                origin = renderPayload.originMessage,
                                loadedMessages = renderPayload.messages,
                            )
                        } else {
                            outlineState.railShown
                        }
                    } else {
                        false
                    }
                } else {
                    false
                }
            val reserveOutlineRailInset = if (reserveOutlineRail) ThreadOutlineRailInset else 0.dp
            CompositionLocalProvider(
                LocalThreadMessageDisplayPreferences provides hoistedMessageDisplayPreferences,
                LocalThreadMessageGutterClockWidth provides hoistedGutterClockWidth,
                LocalThreadMessageRowStrings provides hoistedRowStrings,
            ) {
            val longMessageTopContentInsetPx =
                with(LocalDensity.current) {
                    ((if (offlineLastKnownChrome.insetActive) ThreadOfflineLastKnownTipHeight else 0.dp) +
                        threadFindBarTopInset).roundToPx()
                }
            SideEffect {
                longMessageCollapseController.topContentInsetPx = longMessageTopContentInsetPx
            }
            val viewportPlacedModifier =
                remember(longMessageCollapseController, inPlaceSelectionViewportHost) {
                    Modifier.onPlaced { coordinates ->
                        longMessageCollapseController.onViewportPlaced(coordinates)
                        // Plain-field capture when idle (zero snapshot writes); keeps the list's
                        // viewport ready if a hardware pointer connects mid-session (#proj-mobile:#87).
                        inPlaceSelectionViewportHost?.onViewportPlaced(coordinates)
                    }
                }
            LazyColumn(
                state = listState.raw,
                reverseLayout = reverseLayout,
                modifier = Modifier.fillMaxSize()
                    .detachSafeLazyListPrefetch(threadListPrefetch)
                    .then(viewportPlacedModifier)
                    .raftLongMessageCollapseViewport(
                        controller = longMessageCollapseController,
                        verticalContentPaddingPx =
                            with(LocalDensity.current) {
                                (if (offlineLastKnownChrome.insetActive) ThreadOfflineLastKnownTipHeight else 0.dp).roundToPx()
                            },
                        autoFoldEnabled = longMessageAutoFoldEnabled,
                        compactMode = longMessageCollapseEnabled,
                    )
                    // Initial focused alignment and reading anchor: must run post-measure/layout
                    // (not inside onPlaced, where UNDISPATCHED scrollToItem -> forceRemeasure throws).
                    .onGloballyPositioned {
                        alignInitialFocusedAfterLayout()
                        keepReadingAnchorAfterLayout()
                    }
                    // The forward layout keeps the newest message on the composer in the same
                    // measure pass as an IME/composer resize or a realtime tail append, instead
                    // of a correction one frame later (see RaftThreadImeLayout.kt).
                    .raftThreadTailLayoutAnchor(
                        listState = listState,
                        inputs =
                            ThreadTailLayoutAnchorInputs(
                                reverseLayout = reverseLayout,
                                followingLatest =
                                    viewportControllerState.intent == LazyViewportIntent.FollowingLatest,
                                itemCount = lazyItemCount,
                                firstMessageId = renderPayload.messages.firstOrNull()?.id,
                                lastMessageId = renderPayload.messages.lastOrNull()?.id,
                                newerPageCycleActive = newerPageCycleActive,
                                newerHistoryAvailable = renderPayload.canLoadMoreAfter,
                                imeProgrammaticViewportPolicy = imeProgrammaticViewportPolicy
                            ),
                        onTransition = { transition ->
                            when (transition) {
                                is ThreadTailLayoutAnchorTransition.Started -> {
                                    val state = transition.state
                                    diagnosticsLogger(
                                        "thread_tail_layout_anchor action=pin_tail_start " +
                                            "viewport=${state.previousViewportPx}->${state.nextViewportPx} " +
                                            "items=${state.previousItemCount}->${state.nextItemCount}"
                                    )
                                }
                                is ThreadTailLayoutAnchorTransition.Ended ->
                                    diagnosticsLogger(
                                        "thread_tail_layout_anchor action=pin_tail_end " +
                                            "passes=${transition.pinnedPasses}"
                                    )
                            }
                        }
                    )
                    // A task head's title / description editor stays in place while the keyboard
                    // comes up, instead of the bottom-up list pushing it up under the top bar
                    // (artin, Android 1.39.0; see RaftThreadImeLayout.kt).
                    .raftThreadTaskHeadEditAnchor(
                        listState = listState,
                        editing = { taskHeadRow?.scrollState?.edit?.isOpen == true },
                        headKey = ThreadOlderMessagesListItemKey,
                        imeProgrammaticViewportPolicy = imeProgrammaticViewportPolicy,
                    )
                    // Outside the list's scroll, so it sees every change first once it claimed.
                    .then(timeRevealModifier)
                    .keyboardDismissModeInteractiveIOS()
                    // A mouse wheel or trackpad scrolls without a touch: the touch listener below
                    // never sees it (task #253 / #258).
                    .threadListWheelScroll(
                        userScrollGeneration = userScrollGeneration,
                        newerGestureDemandTracker = newerGestureDemandTracker,
                        onReaderWheelScroll = onReaderWheelScroll,
                    )
                    .touchListenerWithConfiguration { type, position, touchSlop ->
                        newerGestureDemandTracker.onTouch(
                            type = type,
                            pointerY = position.y,
                            touchSlop = touchSlop
                        )
                        when (type) {
                            TouchType.Down -> {
                                timelinePlacementTracker.clear()
                                newerPointerGestureActive = true
                                dispatchViewportEvent(LazyViewportEvent.PointerDown)
                            }
                            TouchType.Move -> {
                                timelinePlacementTracker.clear()
                                dispatchViewportEvent(LazyViewportEvent.PointerMove)
                            // Count every direct pointer move, not inertial/programmatic
                            // scrolling. Older-page completion may safely cancel the
                            // original top fling and restore its message anchor, but a
                            // new/continued drag after the request started owns the
                            // viewport and must never be yanked back.
                            userScrollGeneration.value += 1
                            // A user drag retires the pending focused-message
                            // anchor request: growth-driven retries must never
                            // scroll against an interacting user (task #554).
                            val pendingAnchorIdentity = pendingFocusedMessageAnchorIdentityState.value
                            if (
                                pendingAnchorIdentity != null &&
                                scrollInterruptedFocusedMessageAnchorIdentity != pendingAnchorIdentity
                            ) {
                                scrollInterruptedFocusedMessageAnchorIdentity = pendingAnchorIdentity
                            }
                            if (latestLocalSendBottomAnchorActiveKey != null) {
                                latestLocalSendBottomAnchorActiveKey = null
                                allowBottomAutoAnchor = false
                            }
                            }
                            TouchType.Up -> {
                                newerPointerGestureActive = false
                                val settlingEpoch = viewportControllerState.epoch
                                coroutineScope.launch { settleReaderScroll(settlingEpoch) }
                            }
                        }
                    }
                    .alpha(
                        threadMessagesListAlpha(
                            initialBottomAnchorReady = initialBottomAnchorReady,
                            latestItemIndex = latestItemIndex,
                            revealLatestLocalSendBeforeInitialAnchor = revealLatestLocalSendBeforeInitialAnchor
                        )
                    ),
                verticalArrangement = if (sparseTopAnchored) Arrangement.Top else Arrangement.Bottom,
                contentPadding =
                    PaddingValues(
                        top =
                            (if (offlineLastKnownChrome.insetActive) ThreadOfflineLastKnownTipHeight else 0.dp) +
                                threadFindBarTopInset,
                        start = threadTimelineOuterInset(),
                        // The thread timeline's rail keeps clear of message content (web `--message-rail-inset`).
                        end = threadTimelineOuterInset() + reserveOutlineRailInset,
                    ),
            ) {
            threadMessageItems(
                renderConfig = renderConfig,
                messageBodyTextStyle = messageBodyTextStyle,
                timelineSlice = timelineSlice,
                replyMetadataByParentId = replyMetadataByParentId,
                activeReplyDraftParentMessageIds = activeReplyDraftParentMessageIds,
                linkedTasksProjection = linkedTasksProjection,
                highlightedMentions = highlightedMentions,
                agentStatusResolver = agentStatusResolver,
                memberAvatarResolver = memberAvatarResolver,
                memberModelLabelResolver = memberModelLabelResolver,
                inlineReplyParticipantsById = inlineReplyParticipantsById,
                pendingActionCardIds = pendingActionCardIds,
                attachmentOpenStates = attachmentOpenStates,
                writeActionsEnabled = writeActionsEnabled,
                currentServerSlug = currentServerSlug,
                contentExtrasVisible = contentExtrasVisible,
                longMessageCollapseEnabled = longMessageCollapseEnabled,
                isMarkdownTagValid = isMarkdownTagValid,
                markdownTagContextSignature = markdownTagContextSignature,
                resolveMarkdownTagLabel = resolveMarkdownTagLabel,
                activeMarkdownTagKey = activeMarkdownTagKey,
                onThreadEvent = onThreadEvent,
                onOpenMember = onOpenMember,
                onExternalAuthor = onExternalAuthor,
                onMentionAuthor = onMentionAuthor,
                onOpenMarkdownTag = onOpenMarkdownTag,
                onOpenMarkdownUrl = onOpenMarkdownUrl,
                quotedPermalinkLoader = quotedPermalinkLoader,
                diagnosticsLogger = diagnosticsLogger,
                shareSelectionActive = shareSelectionActive,
                shareSelectionCaptureActive = shareSelectionCaptureActive,
                shareSelectionCaptureTailPaddingActive = shareSelectionCaptureTailPaddingActive,
                selectedShareMessageIds = selectedShareMessageIds,
                onShareSelectionBounds = onShareSelectionBounds,
                onForwardMessage = onForwardMessage,
                onToggleShareSelection = onToggleShareSelection,
                onOpenForwardBundle = onOpenForwardBundle,
                translationStore = translationStore,
                translationState = translationState,
                renderPayload = renderPayload,
                taskHeadRow = taskHeadRow,
                listHiddenHistory = listHiddenHistory,
                historyPaywall = historyPaywall,
                peerReadReceipts = peerReadReceipts,
                dmReadStatusMessageId = dmReadStatusMessageId,
                showReplyLoadingSkeleton = showReplyLoadingSkeleton,
                showReplyEmptyState = showReplyEmptyState,
                replyLoadingSkeletonVisible = replyLoadingSkeletonVisible,
                suppressOriginLoadingPlaceholder = suppressOriginLoadingPlaceholder,
                olderBoundaryStatusSpec = olderBoundaryStatusSpec,
                visibleBoundaryLoadingSlot = visibleBoundaryLoadingSlot,
                bottomSpacerAndAnchorTrailingHeight = bottomSpacerAndAnchorTrailingHeight,
                reverseLayout = reverseLayout,
                listState = listState,
                messageListKeys = messageListKeys,
                threadRowProbeSessionMarker = threadRowProbeSessionMarker,
                firstViewportProbe = firstViewportProbe,
                imeTailDrawProbe = imeTailDrawProbe,
                firstViewportProbeActiveRef = firstViewportProbeActiveRef,
                menuState = menuState,
                longMessageCollapseController = longMessageCollapseController,
                recordMessageItemHeight = recordMessageItemHeight,
                toggleLongMessage = toggleLongMessage,
                onCodeBlockExpand = handleCodeBlockExpand,
                onCodeBlockCollapse = handleCodeBlockCollapse,
                keepReadingAnchorAfterLayout = keepReadingAnchorAfterLayout,
                onThreadEventKeepingAnchor = onThreadEventKeepingAnchor,
                activeFocusedMessageIdState = activeFocusedMessageIdState,
                alignInitialFocusedAfterLayout = alignInitialFocusedAfterLayout,
                activeInlineSearchMessageId = activeInlineSearchMessageId,
                systemMessageFolds = systemMessageFolds,
                taskHandoffTimelineById = taskHandoffTimelineById,
                openedSystemMessageIdsState = openedSystemMessageIdsState,
                toggleSystemMessageGroup = toggleSystemMessageGroup,
                requestRowExpandReveal = requestRowExpandReveal,
                handoffReasonMarkdown = handoffReasonMarkdown,
                requestNewerPage = requestNewerPage,
                outlineOriginJumpRequestState = outlineOriginJumpRequestState,
                timeReveal = timeReveal,
            )
            }
            }
        if (threadFind != null) {
            ThreadFindBarHost(
                controller = threadFind,
                modifier = Modifier.align(Alignment.TopCenter)
                    .zIndex(ThreadInlineSearchBarZIndex)
                    .onSizeChanged { size -> threadFindBarHeightPx = size.height }
            )
        }
        RaftScrollFrameSignalEffect(list = "thread") { listState.isScrollInProgress }
        val jumpToastPager = LocalActivity.current.getPager() as? Pager
        val jumpToastBridge = remember(jumpToastPager) { jumpToastPager?.let { Utils.bridgeModule(it.pagerId) } }
        val jumpLoadFailedLabel = stringResource(Res.string.thread_jump_load_failed)
        val jumpRetryLabel = stringResource(Res.string.common_retry)
        lateinit var onBackToBottomClick: () -> Unit
        onBackToBottomClick = onClick@{
            // One tap is one jump: further taps while it loads or scrolls do nothing (no second request).
            if (backToBottomInteractionGuardActiveState.value) {
                diagnosticsLogger(
                    "thread_back_to_bottom_click result=ignored reason=in_flight loading=${backToBottomLoadingState.value}"
                )
                return@onClick
            }
            // Keep both the visual button and its native dispatch
            // capture sibling mounted until the scroll has settled.
            // Removing them from inside the release callback lets the
            // host finish the same pointer sequence on the message row
            // underneath (Hands 71862159). Activity's "x updates"
            // button follows the same lifetime rule: it clears its
            // visibility state only after the scroll completes.
            backToBottomInteractionGuardActiveState.value = true
            timelinePlacementTracker.clear()
            // Explicit user navigation: end any active open trace as UserTookOver before retiring
            // focus or jumping to latest (#proj-mobile:#258).
            listState.noteUserNavigation()
            // A focused Activity/message anchor owns the viewport for a
            // short stabilization session. Back-to-bottom is an
            // explicit replacement viewport intent, so retire that
            // session before moving the list. Otherwise its next
            // drift probe sees the focused row leave the viewport and
            // immediately re-anchors above the bottom (Hands
            // edecc106).
            val retiredFocusedAnchorIdentity =
                focusedAnchorIdentityForViewportReplacement(
                    pendingIdentity = pendingFocusedMessageAnchorIdentityState.value,
                    sessionIdentity = focusedAnchorSessionIdentity
                )
            if (retiredFocusedAnchorIdentity != null) {
                scrollInterruptedFocusedMessageAnchorIdentity = retiredFocusedAnchorIdentity
                activeFocusedMessageId = null
            }
            diagnosticsLogger(
                "thread_back_to_bottom_click latestItemIndex=$latestItemIndex " +
                    "retiredFocusedAnchor=${retiredFocusedAnchorIdentity != null} " +
                    "canLoadMoreAfter=${renderPayload.canLoadMoreAfter}"
            )
            // The newest messages are not loaded: the jump asks for them first, and says so.
            backToBottomLoadingState.value = renderPayload.canLoadMoreAfter
            coroutineScope.launch {
                try {
                    val clickUserScrollGeneration = userScrollGeneration.value
                    val outcome =
                        try {
                            onJumpToLatest()
                        } finally {
                            backToBottomLoadingState.value = false
                        }
                    val canonicalTailLoaded = outcome == ThreadLatestJumpOutcome.Landed
                    if (outcome == ThreadLatestJumpOutcome.Failed) {
                        // The button is back (not busy); the toast names the failure, with the failed
                        // request's trace ID when there is one, and offers the jump again.
                        jumpToastBridge?.errorToastWithRetry(
                            content = jumpLoadFailedLabel,
                            retryLabel = jumpRetryLabel,
                            onRetry = { onBackToBottomClick() },
                        )
                    }
                    if (
                        !shouldCompleteThreadBackToBottom(
                            canonicalTailLoaded = canonicalTailLoaded,
                            clickUserScrollGeneration = clickUserScrollGeneration,
                            currentUserScrollGeneration = userScrollGeneration.value
                        )
                    ) {
                        diagnosticsLogger(
                            "thread_back_to_bottom_settlement result=yielded " +
                                "canonicalTailLoaded=$canonicalTailLoaded " +
                                "clickUserScrollGeneration=$clickUserScrollGeneration " +
                                "currentUserScrollGeneration=${userScrollGeneration.value}"
                        )
                        return@launch
                    }
                    allowBottomAutoAnchor = true
                    dispatchViewportEvent(
                        LazyViewportEvent.FollowLatest(canOverrideUserDragging = true)
                    )
                    val commandId = viewportControllerState.pendingCommand?.id
                    if (commandId != null) {
                        awaitViewportCommandSettlement(commandId)
                    }
                } finally {
                    // A new user drag can cancel the scroll mutation.
                    // Always release the guard, but only after Android's
                    // native release frame can no longer be retargeted.
                    withContext(NonCancellable) {
                        delay(ThreadBackToBottomReleaseGuardMillis)
                        backToBottomInteractionGuardActiveState.value = false
                    }
                }
            }
        }
        val unreadThreadJumpActive =
            jumpInputs.unreadThreadPillEnabled &&
                routeActive &&
                hostForeground &&
                !inlineSearchVisible &&
                !shareSelectionCaptureActive
        val unreadThreadJump =
            if (unreadThreadJumpActive) {
                projectThreadUnreadThreadJump(
                    unreadThreadIds = unreadThreadIds,
                    messages = jumpParentCandidates,
                    visibleMessageIndexes = visibleMessageIndexes,
                    dismissedAtCount = unreadThreadJumpDismissedAtCount,
                    unloadedParents = jumpInputs.unreadThreadParents,
                    loadedRange =
                        ThreadJumpLoadedRange(
                            newestCreatedAtEpochMillis = renderPayload.messages.lastOrNull()?.createdAtEpochMillis,
                            hasNewer = renderPayload.canLoadMoreAfter,
                        ),
                )
            } else {
                null
            }
        val unreadThreadPill: @Composable (ThreadUnreadThreadJump) -> Unit = { jump ->
            ThreadUnreadThreadJumpPill(
                jump = jump,
                busy = jumpInputs.jumpLoading,
                onJump = {
                    // Web: busy from the tap until the parent lands; a second tap does nothing.
                    if (!jumpInputs.jumpLoading) {
                        listState.noteUserNavigation()
                        diagnosticsLogger(
                            "thread_unread_thread_jump_click direction=${jump.direction} count=${jump.count} " +
                                "target=${jump.targetMessageId.take(8)}"
                        )
                        onThreadEvent(
                            when (jump.historyAction) {
                                ThreadUnreadJumpHistoryAction.FocusParent -> ThreadJumpToUnreadThreadParentAction
                                ThreadUnreadJumpHistoryAction.OpenThread -> ThreadOpenUnreadThreadPastHistoryAction
                                ThreadUnreadJumpHistoryAction.FocusParentAndRead -> ThreadJumpToUnreadThreadPastHistoryAction
                            },
                            jump.targetMessageId,
                            threadChannelId = jump.targetThreadChannelId,
                        )
                    }
                },
                onDismiss = { unreadThreadJumpDismissedAtCount = jump.count },
            )
        }
        val nextUnreadThread = unreadThreadJump?.takeIf { it.direction == ThreadUnreadThreadJumpDirection.Next }
        // Select to here (ThreadSelectToHere.kt, web useSelectToHere): in select mode, while the
        // anchor is out of view. Only reads the viewport; a tap changes the selection, never the
        // scroll position, so no viewport intent is taken here.
        val selectToHere = shareSelectToHere?.takeIf { shareSelectionActive && !shareSelectionCaptureActive }
        val selectToHereOrderedIds =
            remember(renderPayload.originMessage?.id, renderPayload.messages) {
                listOfNotNull(renderPayload.originMessage?.id) + renderPayload.messages.map { it.id }
            }
        val selectToHereKeyToMessageId =
            remember(renderPayload.originMessage?.id, messageListKeys) {
                buildMap<Any, String> {
                    renderPayload.originMessage?.id?.let { put(ThreadOriginListItemKey, it) }
                    putAll(messageListKeys.messageIdByKey)
                }
            }
        val selectToHereVisibleRowMinPx = with(LocalDensity.current) { ThreadSelectToHereVisibleRowMin.roundToPx() }
        // What covers the list's bottom: the active bottom status row.
        val selectToHereBottomOcclusionPx =
            with(LocalDensity.current) { if (listEndLine.shown) listEndLine.height.roundToPx() else 0 }
        val selectToHereVisibleIds: () -> List<String> = {
            val info = listState.layoutInfo
            threadSelectToHereVisibleMessageIds(
                rows = info.visibleItemsInfo.map { ThreadSelectToHereRow(it.key, it.offset, it.size) },
                viewportStart = info.viewportStartOffset,
                viewportEnd = info.viewportEndOffset - selectToHereBottomOcclusionPx,
                minVisiblePx = selectToHereVisibleRowMinPx,
                keyToMessageId = selectToHereKeyToMessageId,
            )
        }
        val selectToHereAnchorId = selectToHere?.anchorId
        val selectToHereDirection by remember(
            listState,
            selectToHereAnchorId,
            selectToHereOrderedIds,
            selectToHereKeyToMessageId,
            selectToHereVisibleRowMinPx,
            selectToHereBottomOcclusionPx,
        ) {
            derivedStateOf {
                selectToHereAnchorId?.let { anchor ->
                    threadSelectToHereDirection(selectToHereOrderedIds, anchor, selectToHereVisibleIds())
                }
            }
        }
        val selectToHerePillDirection = selectToHereDirection.takeIf { selectToHere != null }
        val entryUnreadJumpContext =
            ThreadEntryUnreadJumpContext(
                routeActive = routeActive,
                hostForeground = hostForeground,
                inlineSearchVisible = inlineSearchVisible,
                topObstructionInset =
                    threadFindBarTopInset +
                        (if (offlineLastKnownChrome.tipVisible) ThreadOfflineLastKnownTipHeight else 0.dp),
                endObstructionInset = reserveOutlineRailInset,
                entryUnreadLatch = jumpInputs.entryUnreadLatch,
                userScrollGeneration = userScrollGeneration,
                longMessageCollapseController = longMessageCollapseController,
                timelinePlacementTracker = timelinePlacementTracker,
                allowBottomAutoAnchorState = allowBottomAutoAnchorState,
                initialBottomAnchorReadyState = initialBottomAnchorReadyState,
                latestLocalSendBottomAnchorActiveKeyState = latestLocalSendBottomAnchorActiveKeyState,
                pendingKeyboardBottomAnchorState = pendingKeyboardBottomAnchorState,
                activeFocusedMessageIdState = activeFocusedMessageIdState,
                pendingFocusedMessageAnchorIdentityState = pendingFocusedMessageAnchorIdentityState,
                focusedAnchorState = focusedAnchorState,
                viewportControllerMutableState = viewportControllerMutableState,
                viewportLayoutGenerationState = viewportLayoutGenerationState,
                dispatchViewportEvent = dispatchViewportEvent,
                awaitViewportCommandSettlement = { commandId -> awaitViewportCommandSettlement(commandId) },
            )
        ThreadMessagesListOverlays(
            shareSelectionActive = shareSelectionActive,
            shareSelectionCaptureActive = shareSelectionCaptureActive,
            renderPayload = renderPayload,
            renderConfig = renderConfig,
            messageListKeys = messageListKeys,
            listState = listState,
            listWidthPxState = lazyWindowViewportWidthPxState,
            reverseLayout = reverseLayout,
            agentTyping = agentTyping,
            failedTurns = failedTurns,
            workerConversation = activeWorkerConversation,
            agentTypingLineShown = agentTypingLineShown,
            bottomLine = bottomLine,
            bottomLineHeight = effectiveBottomLineHeight,
            onFailedTurnLineHeightMeasured = { measuredFailedTurnLineHeight = it },
            outlineOriginJumpRequestState = outlineOriginJumpRequestState,
            selectToHere = selectToHere,
            selectToHereOrderedIds = selectToHereOrderedIds,
            selectToHereVisibleIds = selectToHereVisibleIds,
            selectToHerePillDirection = selectToHerePillDirection,
            threadInstanceKey = threadInstanceKey,
            latestItemIndex = latestItemIndex,
            initialBottomAnchorReady = initialBottomAnchorReady,
            pendingKeyboardBottomAnchor = pendingKeyboardBottomAnchor,
            allowBottomAutoAnchor = allowBottomAutoAnchor,
            newerPageCycleActive = newerPageCycleActive,
            conversationUnreadCount = jumpInputs.conversationUnreadCount,
            newMessagesBelowState = newMessagesBelowState,
            backToBottomInteractionGuardActiveState = backToBottomInteractionGuardActiveState,
            backToBottomLoadingState = backToBottomLoadingState,
            onBackToBottomClick = onBackToBottomClick,
            unreadThreadJump = unreadThreadJump,
            nextUnreadThread = nextUnreadThread,
            unreadThreadPill = unreadThreadPill,
            entryUnreadJump = entryUnreadJumpContext,
            longMessageCollapseController = longMessageCollapseController,
            onThreadEvent = onThreadEventKeepingAnchor,
            diagnosticsLogger = diagnosticsLogger,
        )
        ThreadMessageMenuOverlays(
            menuState = menuState,
            renderPayload = renderPayload,
            linkedTasksProjection = linkedTasksProjection,
            replyMetadataByParentId = replyMetadataByParentId,
            activeReplyDraftParentMessageIds = activeReplyDraftParentMessageIds,
            writeActionsEnabled = writeActionsEnabled,
            newMessageMenuEnabled = newMessageMenuEnabled,
            translationStore = translationStore,
            translationState = translationState,
            taskAssigneeOptions = taskAssigneeOptions,
            agentStatusResolver = agentStatusResolver,
            adaptiveSharedStores = adaptiveSharedStores,
            coroutineScope = coroutineScope,
            messageBodyTextStyle = messageBodyTextStyle,
            onThreadEvent = onThreadEvent,
            onThreadEventKeepingAnchor = onThreadEventKeepingAnchor,
            onForwardMessage = onForwardMessage,
            onEnterShareSelection = onEnterShareSelection,
            diagnosticsLogger = diagnosticsLogger,
        )
    }
    }
    }
}

private fun handleThreadCodeBlockExpand(
    messageId: String,
    listItemIndex: Int,
    outerWasCollapsed: Boolean,
    heightGrowPx: Int,
    reverseLayout: Boolean,
    listState: ThreadListViewport,
    timelinePlacementTracker: ThreadTimelinePlacementTracker,
    viewportLayoutGeneration: Long,
    keepTappedRow: (String, Int, Boolean) -> Unit,
    dispatchViewportEvent: (LazyViewportEvent) -> Unit,
    toggleLongMessage: (String, Int) -> Unit,
    diagnosticsLogger: (String) -> Unit,
) {
    if (outerWasCollapsed) {
        toggleLongMessage(messageId, listItemIndex)
        return
    }
    timelinePlacementTracker.clear()
    val forwardItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listItemIndex }
    if (forwardItem != null && !listState.isScrollInProgress) {
        listState.noteUserNavigation()
        if (reverseLayout) {
            keepTappedRow(messageId, forwardItem.offset, true)
        } else {
            dispatchViewportEvent(
                LazyViewportEvent.Anchor(
                    target = LazyViewportAnchorTarget.Message(messageId),
                    offset = forwardItem.offset,
                    layoutGeneration = viewportLayoutGeneration,
                    fallback = LazyViewportAnchorFallback.Free,
                )
            )
        }
    }
    diagnosticsLogger(
        "thread_code_block_toggle messageId=${messageId.take(8)} expanded=true " +
            "outerWasCollapsed=false grow=$heightGrowPx reverse=$reverseLayout"
    )
}

private fun handleThreadCodeBlockCollapse(
    messageId: String,
    listItemIndex: Int,
    codeBlockTopInWindowPx: Float?,
    heightShrinkPx: Int,
    reverseLayout: Boolean,
    controller: RaftLongMessageCollapseController,
    listState: ThreadListViewport,
    timelinePlacementTracker: ThreadTimelinePlacementTracker,
    viewportIntent: LazyViewportIntent,
    viewportLayoutGeneration: Long,
    expandRevealOwner: ThreadExpandRevealOwner,
    keepTappedRow: (String, Int, Boolean) -> Unit,
    dispatchViewportEvent: (LazyViewportEvent) -> Unit,
    diagnosticsLogger: (String) -> Unit,
) {
    timelinePlacementTracker.clear()
    expandRevealOwner.cancel()
    val forwardItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listItemIndex }
    val rawCount = listState.raw.layoutInfo.totalItemsCount
    val rawIndex = if (reverseLayout) reversedThreadListIndex(listItemIndex, rawCount) else listItemIndex
    val rawItem = listState.raw.layoutInfo.visibleItemsInfo.firstOrNull { it.index == rawIndex }
    val viewportTopInWindow = controller.viewportTopInWindowPx()
    val codeBlockTopInViewport =
        if (codeBlockTopInWindowPx != null && viewportTopInWindow != null) {
            (codeBlockTopInWindowPx - (viewportTopInWindow + controller.topContentInsetPx)).roundToInt()
        } else {
            forwardItem?.offset ?: 0
        }
    val topAboveViewport = codeBlockTopInViewport < 0
    if (forwardItem != null && !listState.isScrollInProgress) {
        listState.noteUserNavigation()
    }
    val ownsViewport =
        forwardItem != null &&
            rawItem != null &&
            !listState.isScrollInProgress &&
            (topAboveViewport || viewportIntent != LazyViewportIntent.FollowingLatest)
    if (ownsViewport && forwardItem != null && rawItem != null) {
        if (!topAboveViewport && reverseLayout) {
            keepTappedRow(messageId, forwardItem.offset, false)
        } else {
            val plan =
                raftCodeBlockCollapseScrollPlan(
                    reverseLayout = reverseLayout,
                    forwardIndex = listItemIndex,
                    totalItemsCount = rawCount,
                    itemTopBefore = forwardItem.offset,
                    rawItemOffsetBefore = rawItem.offset,
                    codeBlockTopBefore = codeBlockTopInViewport,
                    heightShrinkPx = heightShrinkPx,
                )
            plan.rawScrollRequest?.let { request ->
                listState.raw.requestScrollToItem(request.rawIndex, request.scrollOffset)
                listState.noteRawViewportWrite(ThreadViewportOwnerTag.LongMessageToggle)
            }
            dispatchViewportEvent(
                LazyViewportEvent.Anchor(
                    target = LazyViewportAnchorTarget.Message(messageId),
                    offset = plan.desiredTop,
                    layoutGeneration = viewportLayoutGeneration,
                    fallback = LazyViewportAnchorFallback.Free,
                )
            )
        }
    }
    diagnosticsLogger(
        "thread_code_block_toggle messageId=${messageId.take(8)} expanded=false " +
            "codeTop=$codeBlockTopInViewport shrink=$heightShrinkPx anchored=$ownsViewport reverse=$reverseLayout"
    )
}

internal const val ThreadBottomScrollPaddingListItemKey = "thread-page:bottom-scroll-padding"
/**
 * The blank end of the list under the newest message: the list's own 16dp end and, only while the
 * typing / working line shows ([typingLineShown]), the line's slot on top of it
 * ([ThreadAgentTypingListEndHeight]), as the web's AgentTypingListEnd adds its height to the
 * timeline's end. While nobody types or works here the end is the plain end, with no slot
 * (#proj-mobile:#271; 1.28 held the slot in every conversation that could show the line).
 *
 * The line coming or going moves no message a reader is looking at: the list is laid out bottom-up,
 * so a reader resting on the end stays there (the rows ride up by the slot, the newest message
 * clear of the line, and come back when it goes) and a reader scrolled into the history does not
 * see the end change. A non-following intent resting on the end is retired to following first
 * ([threadTypingLineEndFollowsLatest]), so the reading anchor keeper does not put the old position
 * back under the line.
 *
 * The one source for both sides of "the newest message at the bottom": the height of the list's
 * last (spacer) row, and the trailing padding every scroll owner uses for it
 * (`initialBottomAnchorTrailingPaddingPx`: the initial-anchor check, the focused-tail fit, the
 * RenderedBottom anchor). They must stay the same number: a spacer taller than the anchors' padding
 * parks the newest message under the line (Android 1.27.0, #proj-mobile #227).
 */
internal fun threadBottomSpacerAndAnchorTrailingHeight(
    typingLineShown: Boolean,
    lineHeight: androidx.compose.ui.unit.Dp = ThreadAgentTypingLineHeight,
): androidx.compose.ui.unit.Dp =
    if (typingLineShown) 16.dp + lineHeight + 6.dp else 16.dp
/** The list's top inset for the find bar until the bar is measured (its usual height). */
private val ThreadInlineSearchBarTopInset = 58.dp
private const val ThreadInlineSearchBarZIndex = 2f

private data class ThreadNewerPageCycle(
    val id: Long,
    val threadInstanceKey: String,
    val anchor: ThreadVisibleMessageAnchor?,
    val requestViewportEpoch: Long,
    val requestViewportIntent: LazyViewportIntent
)

private const val ThreadBackToBottomReleaseGuardMillis = 64L

/**
 * Whether the message list may open its scroll-ahead (beyond-bounds) window: after the initial
 * bottom placement and the viewport measurement, and not while the page is still sliding in (#171),
 * so a push composes only the rows on screen.
 */
internal fun threadScrollAheadWindowMayOpen(
    initialBottomAnchorReady: Boolean,
    viewportMeasurementReady: Boolean,
    pageInMotion: Boolean
): Boolean = initialBottomAnchorReady && viewportMeasurementReady && !pageInMotion

internal class ThreadMutableBooleanRef(
    var value: Boolean = false,
)

private class ThreadMutableCallbackRef<T>(
    var value: T,
)

/**
 * Mirrors [LocalRaftStackPageLeaving] into [ref] inside a leaf composable so starting a pop-out
 * transition does not invalidate the enclosing [ThreadMessagesListContent] scope.
 */
@Composable
internal fun ThreadPageLeavingTracker(
    ref: ThreadMutableBooleanRef,
) {
    val leaving = LocalRaftStackPageLeaving.current
    SideEffect { ref.value = leaving }
}

/**
 * Opens the post-first-frame scroll-ahead window inside a leaf composable so reading
 * [build.raft.app.nav.LocalRaftStackPageInMotion] and latching [enabledRef] never invalidate the
 * enclosing [ThreadMessagesListContent] scope.
 */
@Composable
internal fun ThreadScrollAheadWindowEffect(
    threadInstanceKey: String,
    initialBottomAnchorReady: Boolean,
    viewportMeasurementReady: Boolean,
    listBeyondBoundsItems: Int,
    enabledRef: ThreadMutableBooleanRef,
    diagnosticsLogger: (String) -> Unit,
) {
    val listPageInMotion = build.raft.app.nav.LocalRaftStackPageInMotion.current
    val currentListBeyondBoundsItems by rememberUpdatedState(listBeyondBoundsItems)
    val currentDiagnosticsLogger by rememberUpdatedState(diagnosticsLogger)
    LaunchedEffect(
        threadInstanceKey,
        initialBottomAnchorReady,
        viewportMeasurementReady,
        listPageInMotion,
    ) {
        if (
            !threadScrollAheadWindowMayOpen(
                initialBottomAnchorReady = initialBottomAnchorReady,
                viewportMeasurementReady = viewportMeasurementReady,
                pageInMotion = listPageInMotion,
            ) ||
            enabledRef.value
        ) {
            return@LaunchedEffect
        }
        // The first frame only needs visible rows. Let that committed viewport
        // draw before enabling the normal scroll-ahead window, so expensive
        // card/Markdown composition does not compete with first paint.
        withFrameNanos { }
        withFrameNanos { }
        enabledRef.value = true
        currentDiagnosticsLogger(
            "thread_initial_beyond_bounds result=enabled_after_first_frame " +
                "items=$currentListBeyondBoundsItems"
        )
    }
}

/**
 * Expanding or collapsing a folded system-message group that ends at the very bottom of a
 * bottom-up (`reverseLayout`) thread while resting at the bottom needs no ReadingAnchorKeeper
 * shove-down or ExpandReveal bounce: staying in [LazyViewportIntent.FollowingLatest] lets the
 * reversed list grow/shrink upward natively in one single frame.
 */
internal fun shouldKeepBottomOwnershipForSystemGroupToggle(
    reverseLayout: Boolean,
    canLoadMoreAfter: Boolean,
    canScrollForward: Boolean,
    viewportIntent: LazyViewportIntent,
    lastMemberId: String,
    newestMessageId: String?,
): Boolean =
    reverseLayout &&
        !canLoadMoreAfter &&
        newestMessageId != null &&
        lastMemberId == newestMessageId &&
        (viewportIntent == LazyViewportIntent.FollowingLatest || !canScrollForward)
