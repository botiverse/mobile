package build.raft.app.thread

import build.raft.app.base.BridgeModule
import build.raft.app.data.RaftHostInUse
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.isRaftHostVisible
import build.raft.app.messages
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown

/** The `thread_render` log and reconcile marker of a conversation page. Runs whenever the page composes. */
@Composable
@NonRestartableComposable
internal fun ThreadRenderReconcileEffect(
    bridge: BridgeModule,
    renderedThread: RaftThreadScreenPayload,
    renderedTimelineSlice: ThreadTimelineSlice,
    performanceGenerationCounter: ThreadPerformanceGenerationCounter,
) {
    val renderSignature = remember(
        renderedThread.instanceId,
        renderedThread.sourceThreadId,
        renderedThread.selectedTab,
        renderedThread.showReplyActions,
        renderedTimelineSlice.status,
        renderedTimelineSlice.messages.size
    ) {
        renderedTimelineSlice.toRenderSignature(
            instanceId = renderedThread.instanceId,
            sourceThreadId = renderedThread.sourceThreadId,
            selectedTab = renderedThread.selectedTab
        )
    }
    val reconcileGeneration = remember(renderSignature) {
        performanceGenerationCounter.nextReconcile()
    }
    LaunchedEffect(renderSignature, reconcileGeneration) {
        bridge.performanceMarker(
            phase = "thread_reconcile_generation",
            routeName = "kuikly_thread",
            threadId = renderSignature.sourceThreadId,
            metadata =
                mapOf(
                    "generation" to reconcileGeneration.toString(),
                    "status" to renderSignature.status,
                    "messages" to renderSignature.messagesSize.toString()
                )
        )
        bridge.log(
            "thread_render instanceId=${renderSignature.instanceId} status=${renderSignature.status} tab=${renderSignature.selectedTab} " +
                "messages=${renderSignature.messagesSize} " +
                "showReplyActions=${renderSignature.showReplyActions} replyRows=${renderSignature.replyRowsSize} " +
                "firstReply=${if (renderSignature.firstReplyId8 == null) "none" else "${renderSignature.firstReplyId8}:${renderSignature.firstReplyCount}/${renderSignature.firstReplyUnreadCount}"}"
        )
    }
}

/** What the page's body reports for its visible reads ([ThreadVisibleReadEffects]). */
internal class ThreadVisibleReadReport(
    /** The rendered visible tail (task #232): the last loaded message on screen; null while none is known. */
    val tailIndex: MutableState<Int?>,
    /** Whether the conversation is in sight ([ThreadConversationInSightReport]); false until the body says so. */
    val conversationInSight: MutableState<Boolean>,
)

/** The tail is the shown thread's; being in sight is the page's, which stays in place when its thread changes. */
@Composable
internal fun rememberThreadVisibleReadReport(threadInstanceKey: String): ThreadVisibleReadReport {
    val tailIndex = remember(threadInstanceKey) { mutableStateOf<Int?>(null) }
    val conversationInSight = remember { mutableStateOf(false) }
    return remember(tailIndex) { ThreadVisibleReadReport(tailIndex, conversationInSight) }
}

/**
 * Reports whether the person can see the conversation this stands in, for its reads (web
 * `useCoversMainChat`, slock #19644): not while a side card covers it ([covered]: beside it, a card
 * covers nothing), nor while its pane is behind a row tab ([LocalRaftPaneGridColumnShown]). Placed
 * in the page's body, inside every grid the page stands in or declares.
 */
@Composable
internal fun ThreadConversationInSightReport(covered: Boolean, onChange: (Boolean) -> Unit) {
    val inSight = !covered && LocalRaftPaneGridColumnShown.current
    val latestOnChange by rememberUpdatedState(onChange)
    DisposableEffect(inSight) {
        latestOnChange(inSight)
        onDispose { latestOnChange(false) }
    }
}

/**
 * Marks what is on screen as read. Restartable so [visibleReadReport] updates recompose
 * only this leaf instead of the enclosing thread route. Out of sight
 * ([ThreadVisibleReadReport.conversationInSight]) the page stays active (it loads and takes live updates) but
 * reads nothing; in sight again it reads what is on screen then.
 */
@Composable
internal fun ThreadVisibleReadEffects(
    bridge: BridgeModule,
    threadViewModel: SharedThreadViewModel,
    storeScope: RaftShellStoreScope,
    active: Boolean,
    renderedThread: RaftThreadScreenPayload,
    renderedTimelineSlice: ThreadTimelineSlice,
    renderSliceState: State<SharedThreadRenderSlice>,
    visibleReadReport: ThreadVisibleReadReport,
    threadHostForegroundState: State<Boolean>,
) {
    val renderSlice by renderSliceState
    val visibleReadTailIndex by visibleReadReport.tailIndex
    val threadHostForeground by threadHostForegroundState
    val conversationInSight by visibleReadReport.conversationInSight
    val seen = active && conversationInSight
    LaunchedEffect(visibleReadTailIndex) {
        bridge.log(
            "thread_read_tail index=${visibleReadTailIndex?.toString() ?: "null"} " +
                "firstMessageListItemIndex=${renderedTimelineSlice.firstMessageListItemIndex()} " +
                "messageCount=${renderedTimelineSlice.messages.size}"
        )
    }
    val visibleReadMarkerKey =
        remember(
            renderedThread.sourceThreadId,
            renderedTimelineSlice.status,
            renderedTimelineSlice.messages.size,
            renderedTimelineSlice.messages.lastOrNull()?.id,
            renderedTimelineSlice.messages.lastOrNull()?.seq,
            visibleReadTailIndex,
            renderedThread.missedAfterSeq,
            renderedThread.canLoadMoreAfter,
        ) {
            renderedTimelineSlice.visibleReadMarkerKey(
                sourceThreadId = renderedThread.sourceThreadId,
                visibleTailIndex = visibleReadTailIndex,
                missedAfterSeq = renderedThread.missedAfterSeq,
            )?.let { key ->
                // The same tail stops, or starts, being the live one: read on sight only while it is.
                if (renderedThread.canLoadMoreAfter) "$key:more" else key
            }
    }
    // Seen = read only while the window is in use (desktop: focused, input in the last 3 minutes).
    // Keyed on it so coming back reads what is in front of the person then (web seenReadCatchUp).
    val hostInUse by RaftHostInUse.inUse.collectAsState()
    LaunchedEffect(visibleReadMarkerKey, seen, threadHostForeground, hostInUse, renderSlice.writeActionsEnabled) {
        if (
            renderSlice.writeActionsEnabled &&
            shouldMarkThreadVisibleRead(
                routeActive = seen,
                observedHostForeground = threadHostForeground,
                currentHostVisibility = isRaftHostVisible(storeScope.shellInstanceId),
                markerKey = visibleReadMarkerKey,
                hostInUse = hostInUse
            )
        ) {
            threadViewModel.dispatch(SharedThreadIntent.MarkVisibleRead(visibleReadTailIndex))
        } else if (!seen || !threadHostForeground || !hostInUse) {
            // fb-4440a18c: left, covered by another page or a side card, or in the background. The store's
            // deferred / queued reads for this page must not go out now.
            threadViewModel.dispatch(SharedThreadIntent.VisibleReadHidden)
        }
    }
    DisposableEffect(threadViewModel) {
        onDispose { threadViewModel.dispatch(SharedThreadIntent.VisibleReadHidden) }
    }
}
