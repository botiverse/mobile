package build.raft.app.thread

import build.raft.app.data.defaultNowMillis
import build.raft.app.messages
import build.raft.app.origin
import build.raft.app.raftNativeDispatchCapture
import build.raft.app.rememberRaftMessageTimeFormat
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.RaftMessageListJumpControls
import build.raft.designsystem.components.RaftMessageListJumpPill
import build.raft.designsystem.components.RaftMessageListJumpSide
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.LocalThreadComposerFloatStack
import build.raft.app.currentRaftDateTimeContext

/** Over the messages, under the typing line, the find bar (at the list's top) and the jump pills. */
private const val ThreadMessageListEndFadeZIndex = 1f
/** Over the messages, under the jump pills and the inline search bar's popups. */
private const val ThreadAgentTypingLineZIndex = 1.5f
/** Viewport-bottom opaque Collapse bar (Appearance "Fold long messages"): over status row, under jump pills. */
private const val ThreadStickyCollapseBarZIndex = 2f
/** Above the list rows and the inline search bar's neighbours, as the old floating pills. */
private const val ThreadJumpControlsZIndex = 5f

/**
 * What `ThreadMessagesListContent` draws over its list, in this order: the end fade, the thread
 * timeline (outline), the typing line, the bottom jump controls (select to here, back to bottom,
 * next unread thread) and the top one (earliest unread thread).
 *
 * Non-restartable: it runs whenever the list's content runs and is never skipped, so the outline's
 * remembered values, the time context's clock read and every state read here behave as when this
 * was inline. Reads stay lazy where they were: [backToBottomLoadingState] is read inside the
 * controls' content, [outlineOriginJumpRequestState] is only written from the outline's jump.
 */
@Composable
@NonRestartableComposable
internal fun BoxScope.ThreadMessagesListOverlays(
    shareSelectionActive: Boolean,
    shareSelectionCaptureActive: Boolean,
    renderPayload: ThreadTimelineSlice,
    renderConfig: ThreadTimelineRenderConfig,
    messageListKeys: ThreadMessageListKeys,
    listState: ThreadListViewport,
    listWidthPxState: IntState,
    reverseLayout: Boolean,
    agentTyping: ThreadAgentTypingUi?,
    failedTurns: ThreadFailedTurnsUi? = null,
    workerConversation: ThreadWorkerConversationUi? = null,
    agentTypingLineShown: Boolean,
    bottomLine: ThreadBottomLine =
        threadBottomLine(
            chipsEnabled = false,
            hasFailedTurns = failedTurns != null,
            hasTyping = agentTyping != null,
            channelWorking = agentTyping?.workingNow != null,
            hasWorkerLine = workerConversation != null,
        ),
    bottomLineHeight: Dp = ThreadAgentTypingLineHeight,
    onFailedTurnLineHeightMeasured: (Dp) -> Unit = {},
    outlineOriginJumpRequestState: MutableState<Int>,
    selectToHere: ThreadShareSelectToHere?,
    selectToHereOrderedIds: List<String>,
    selectToHereVisibleIds: () -> List<String>,
    selectToHerePillDirection: ThreadSelectToHereDirection?,
    threadInstanceKey: String,
    latestItemIndex: Int,
    initialBottomAnchorReady: Boolean,
    pendingKeyboardBottomAnchor: Boolean,
    allowBottomAutoAnchor: Boolean,
    newerPageCycleActive: Boolean,
    conversationUnreadCount: Int,
    newMessagesBelowState: MutableState<ThreadNewMessagesBelow>,
    backToBottomInteractionGuardActiveState: State<Boolean>,
    backToBottomLoadingState: State<Boolean>,
    onBackToBottomClick: () -> Unit,
    unreadThreadJump: ThreadUnreadThreadJump?,
    nextUnreadThread: ThreadUnreadThreadJump?,
    unreadThreadPill: @Composable (ThreadUnreadThreadJump) -> Unit,
    entryUnreadJump: ThreadEntryUnreadJumpContext? = null,
    longMessageCollapseController: RaftLongMessageCollapseController? = null,
    onThreadEvent: ThreadEventHandler,
    diagnosticsLogger: (String) -> Unit,
) {
    var outlineOriginJumpRequest by outlineOriginJumpRequestState
    // The list's end fade (raft-ui MessageListEndFade) and the bottom status row over it
    // (status chips / failed turn / typing / worker line). Hosted in a restartable leaf so reading
    // LocalThreadComposerFloatStack.mentionCardHeight never recomposes ThreadMessagesListContent.
    ThreadBottomStatusOverlay(
        shareSelectionCaptureActive = shareSelectionCaptureActive,
        agentTypingLineShown = agentTypingLineShown,
        bottomLine = bottomLine,
        bottomLineHeight = bottomLineHeight,
        agentTyping = agentTyping,
        failedTurns = failedTurns,
        workerConversation = workerConversation,
        onFailedTurnLineHeightMeasured = onFailedTurnLineHeightMeasured,
    )
    if (longMessageCollapseController != null) {
        ThreadStickyCollapseBarOverlay(
            controller = longMessageCollapseController,
            listState = listState,
            shareSelectionCaptureActive = shareSelectionCaptureActive,
            agentTypingLineShown = agentTypingLineShown,
            bottomLineHeight = bottomLineHeight,
        )
    }
    if (renderPayload.replyThreadSurface && !shareSelectionActive && !shareSelectionCaptureActive) {
        // The thread timeline (web ConversationOutline): the rail in a wide window, the ⋯ menu's
        // Timeline sheet elsewhere; see ThreadOutline.kt.
        // Built on first read only: the viewport is read while the rail or the sheet shows, so a
        // phone without the sheet open never maps its rows.
        val outlineKeyToMessageId =
            remember(renderPayload.originMessage?.id, messageListKeys) {
                lazy {
                    buildMap<Any, String> {
                        renderPayload.originMessage?.id?.let { put(ThreadOriginListItemKey, it) }
                        putAll(messageListKeys.messageIdByKey)
                    }
                }
            }
        val outlineViewport =
            remember(listState, reverseLayout, outlineKeyToMessageId) {
                {
                    val visible = listState.raw.layoutInfo.visibleItemsInfo
                    val topFirst = if (reverseLayout) visible.sortedByDescending { it.offset } else visible.sortedBy { it.offset }
                    val keys = outlineKeyToMessageId.value
                    ThreadOutlineViewport(topFirst.mapNotNull { keys[it.key] })
                }
            }
        val outlineOriginId = renderPayload.originMessage?.id
        val outlineTimeContext =
            currentRaftDateTimeContext(renderConfig.timeContext)
                ?.takeIf { it.resolvedTodayEpochDay() != null }
                ?: renderConfig.timeContext.refreshedAt(defaultNowMillis())
        val outlineMessageTime = rememberRaftMessageTimeFormat()
        val listWidth =
            if (RaftTheme.scale == RaftScale.Wide) {
                with(LocalDensity.current) { listWidthPxState.intValue.toDp() }
            } else {
                0.dp
            }
        ThreadOutlineHost(
            state = LocalThreadOutlineState.current,
            leadingMessageId = renderPayload.parentMessageId ?: outlineOriginId,
            origin = renderPayload.originMessage,
            messages = renderPayload.messages,
            viewport = outlineViewport,
            jumpTargetId = renderPayload.focusedMessageId,
            jumpNonce = renderPayload.focusedMessageRequestNonce,
            listWidth = listWidth,
            // The payload's time context has no "today": without the page's live one every row
            // would show the raw UTC wire timestamp. Same day source as the date dividers; the
            // rows' own format (web ConversationOutline: `formatMessageTime`).
            formatTime = { value ->
                outlineMessageTime.format(value, outlineTimeContext) ?: outlineTimeContext.formatTimestampLabel(value)
            },
            onJump = { messageId ->
                listState.noteUserNavigation()
                // The thread's first message heads the list and isn't among the replies the
                // page focuses: scroll to its row (web `jumpToParent`); a reply is focused.
                if (messageId == (renderPayload.parentMessageId ?: outlineOriginId)) {
                    outlineOriginJumpRequest += 1
                } else {
                    onThreadEvent(ThreadOutlineJumpAction, messageId, null, null)
                }
            },
            modifier = Modifier.zIndex(ThreadJumpControlsZIndex),
        )
    }
    ThreadBottomJumpControlsOverlay(
        threadInstanceKey = threadInstanceKey,
        renderPayload = renderPayload,
        listState = listState,
        latestItemIndex = latestItemIndex,
        initialBottomAnchorReady = initialBottomAnchorReady,
        pendingKeyboardBottomAnchor = pendingKeyboardBottomAnchor,
        allowBottomAutoAnchor = allowBottomAutoAnchor,
        newerPageCycleActive = newerPageCycleActive,
        shareSelectionCaptureActive = shareSelectionCaptureActive,
        conversationUnreadCount = conversationUnreadCount,
        agentTypingLineShown = agentTypingLineShown,
        bottomLineHeight = bottomLineHeight,
        newMessagesBelowState = newMessagesBelowState,
        backToBottomInteractionGuardActiveState = backToBottomInteractionGuardActiveState,
        backToBottomLoadingState = backToBottomLoadingState,
        onBackToBottomClick = onBackToBottomClick,
        selectToHere = selectToHere,
        selectToHereOrderedIds = selectToHereOrderedIds,
        selectToHereVisibleIds = selectToHereVisibleIds,
        selectToHerePillDirection = selectToHerePillDirection,
        nextUnreadThread = nextUnreadThread,
        unreadThreadPill = unreadThreadPill,
        longMessageCollapseController = longMessageCollapseController,
        diagnosticsLogger = diagnosticsLogger,
    )
    val earliestUnreadThread = unreadThreadJump?.takeIf { it.direction == ThreadUnreadThreadJumpDirection.Earliest }
    if (entryUnreadJump != null) {
        ThreadEntryUnreadJumpOverlay(
            threadInstanceKey = threadInstanceKey,
            renderPayload = renderPayload,
            renderConfig = renderConfig,
            listState = listState,
            initialBottomAnchorReady = initialBottomAnchorReady,
            shareSelectionActive = shareSelectionActive,
            shareSelectionCaptureActive = shareSelectionCaptureActive,
            earliestUnreadThread = earliestUnreadThread,
            unreadThreadPill = unreadThreadPill,
            context = entryUnreadJump,
            onFocusUnloadedMessage = { messageId ->
                onThreadEvent(ThreadOutlineJumpAction, messageId, null, null)
            },
            diagnosticsLogger = diagnosticsLogger,
        )
    } else if (earliestUnreadThread != null) {
        RaftMessageListJumpControls(
            modifier = Modifier.align(Alignment.TopCenter).raftSafeAreaHorizontalPadding().zIndex(ThreadJumpControlsZIndex).raftNativeDispatchCapture(),
            side = RaftMessageListJumpSide.Top,
        ) {
            unreadThreadPill(earliestUnreadThread)
        }
    }
}

/**
 * Restartable leaf hosting the list's end fade and the bottom status row (status chips, failed turn,
 * typing, or worker line).
 *
 * When a floating mention card is shown above the composer (`mentionCardHeight > 0.dp`), it pins
 * directly above the composer and covers the status row (#proj-mobile:#665), so the status row and
 * its solid end-fade backing are suppressed ("only the mention card is visible", with zero peeking
 * behind rounded corners or tap/a11y leak-through) and reappear immediately once the mention card
 * is dismissed.
 */
@Composable
internal fun BoxScope.ThreadBottomStatusOverlay(
    shareSelectionCaptureActive: Boolean,
    agentTypingLineShown: Boolean,
    bottomLine: ThreadBottomLine,
    bottomLineHeight: Dp,
    agentTyping: ThreadAgentTypingUi?,
    failedTurns: ThreadFailedTurnsUi?,
    workerConversation: ThreadWorkerConversationUi?,
    onFailedTurnLineHeightMeasured: (Dp) -> Unit = {},
) {
    val mentionCardCoversStatusRow =
        agentTypingLineShown && ((LocalThreadComposerFloatStack.current?.mentionCardHeight ?: 0.dp) > 0.dp)
    val statusRowVisible = agentTypingLineShown && !mentionCardCoversStatusRow
    // The list's end fade (raft-ui MessageListEndFade), always on; while the status row is visible
    // it grows by the line's height, solid under the line (web ChatPanel / ThreadPanel).
    // Except while "Generate image" captures the list: the export reads the window's pixels
    // slice by slice, so an overlay on the list would be baked into every slice that reaches
    // the list's end (artin: a washed-out band mid-image). Same rule as the jump pills above.
    if (!shareSelectionCaptureActive) {
        ThreadMessageListEndFade(
            typingLineShown = statusRowVisible,
            lineHeight = bottomLineHeight,
            modifier = Modifier.align(Alignment.BottomCenter).zIndex(ThreadMessageListEndFadeZIndex),
        )
    }
    if (statusRowVisible) {
        val lineModifier = Modifier.align(Alignment.BottomCenter).zIndex(ThreadAgentTypingLineZIndex)
        when (bottomLine) {
            ThreadBottomLine.StatusChips ->
                if (failedTurns != null) {
                    ThreadFailedTurnLine(
                        failedTurns = failedTurns,
                        agentTyping = agentTyping,
                        onMeasuredHeightDp = onFailedTurnLineHeightMeasured,
                        modifier = lineModifier,
                        chips = true,
                    )
                } else if (agentTyping != null) {
                    ThreadAgentStatusWorkingRow(typing = agentTyping, modifier = lineModifier)
                }
            ThreadBottomLine.FailedTurnLine ->
                if (failedTurns != null) {
                    ThreadFailedTurnLine(
                        failedTurns = failedTurns,
                        agentTyping = agentTyping,
                        onMeasuredHeightDp = onFailedTurnLineHeightMeasured,
                        modifier = lineModifier,
                    )
                }
            ThreadBottomLine.TypingLine ->
                if (agentTyping != null) ThreadAgentTypingLine(typing = agentTyping, modifier = lineModifier)
            ThreadBottomLine.WorkerLine ->
                if (workerConversation != null) ThreadWorkerConversationLine(workerLine = workerConversation, modifier = lineModifier)
            ThreadBottomLine.None -> Unit
        }
    }
}

private data class StickyCollapseScrollSnapshot(
    val firstVisibleItemIndex: Int,
    val firstVisibleItemScrollOffset: Int,
    val visibleItemCount: Int,
    val lastVisibleItemOffset: Int,
)

/**
 * Restartable leaf hosting the viewport-bottom opaque `Collapse` bar (Appearance "Fold long messages",
 * `raft-design#1695`, `#proj-chat:#76`). Sits above the composer / status row / floating mention
 * card and below the bottom jump pills so nothing overlaps. Observes list scroll ONLY while at
 * least one expanded overflowing message or chat code block is mounted (`controller.hasStickyCandidates`).
 */
@Composable
internal fun BoxScope.ThreadStickyCollapseBarOverlay(
    controller: RaftLongMessageCollapseController,
    listState: ThreadListViewport,
    shareSelectionCaptureActive: Boolean,
    agentTypingLineShown: Boolean,
    bottomLineHeight: Dp,
) {
    if (shareSelectionCaptureActive || !controller.autoFoldEnabled) {
        return
    }
    val density = LocalDensity.current
    val floatStack = LocalThreadComposerFloatStack.current
    val baseBottomInset =
        maxOf(
            if (agentTypingLineShown) bottomLineHeight else 0.dp,
            floatStack?.jumpControlsBottomInset ?: 0.dp,
        )
    val baseBottomInsetPx = with(density) { baseBottomInset.toPx() }
    val stickyBarHeightPx = with(density) { RaftLongMessageCollapseStickyBarHeight.toPx() }
    // Keep metrics synced even before the first candidate registers so frame 1 uses exact insets.
    SideEffect {
        controller.updateStickyBarMetrics(
            bottomInsetPx = baseBottomInsetPx,
            stickyBarHeightPx = stickyBarHeightPx,
        )
    }
    if (!controller.hasStickyCandidates) {
        return
    }
    val latestBottomInsetPx = rememberUpdatedState(baseBottomInsetPx)
    val latestStickyBarHeightPx = rememberUpdatedState(stickyBarHeightPx)
    LaunchedEffect(controller, listState, baseBottomInsetPx, stickyBarHeightPx) {
        controller.recomputeStickyCollapseTarget(
            bottomInsetPx = baseBottomInsetPx,
            stickyBarHeightPx = stickyBarHeightPx,
        )
        snapshotFlow {
            val info = listState.raw.layoutInfo
            StickyCollapseScrollSnapshot(
                firstVisibleItemIndex = listState.raw.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.raw.firstVisibleItemScrollOffset,
                visibleItemCount = info.visibleItemsInfo.size,
                lastVisibleItemOffset = info.visibleItemsInfo.lastOrNull()?.offset ?: 0,
            )
        }.collect {
            controller.recomputeStickyCollapseTarget(
                bottomInsetPx = latestBottomInsetPx.value,
                stickyBarHeightPx = latestStickyBarHeightPx.value,
            )
        }
    }
    val target = controller.activeStickyCollapseTarget ?: return
    val hairlineColor = RaftTheme.colors.lineHairline
    val startPadding = with(density) { target.startOffsetPx.toDp() }
    val endPadding = with(density) { target.endOffsetPx.toDp() }
    val label = stringResource(Res.string.thread_long_message_collapse)
    Box(
        modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = baseBottomInset)
                .fillMaxWidth()
                .height(RaftLongMessageCollapseStickyBarHeight)
                .zIndex(ThreadStickyCollapseBarZIndex)
                .raftNativeDispatchCapture()
                .background(RaftTheme.colors.layerCanvas)
                .drawBehind {
                    val strokePx = 1.dp.toPx()
                    drawLine(
                        color = hairlineColor,
                        start = Offset(0f, strokePx * 0.5f),
                        end = Offset(size.width, strokePx * 0.5f),
                        strokeWidth = strokePx,
                    )
                }
                // Sibling pointer barrier on the opaque bar so taps on the empty strip to the side
                // of the Collapse link never fall through to the message row underneath.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val up = waitForUpOrCancellation()
                        if (up != null && up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                            up.consume()
                        }
                    }
                }
                .testTag(RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BAR_TAG),
        contentAlignment = if (target.alignEnd) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft,
    ) {
        RaftTextLink(
            text = label,
            onClick = target.onCollapse,
            modifier =
                Modifier
                    .then(
                        if (target.alignEnd) {
                            Modifier.absolutePadding(right = endPadding)
                        } else {
                            Modifier.absolutePadding(left = startPadding)
                        }
                    )
                    .testTag(RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BUTTON_TAG),
            style = RaftTheme.typography.footnote,
        )
    }
}

/**
 * Restartable leaf hosting the Back-to-bottom viewport signals, new-messages-below tracker, and
 * bottom jump pills so [rememberThreadBackToBottomViewportSignals] and [listState.isScrollInProgress]
 * never recompose the enclosing 3,000-line [ThreadMessagesListContent] on frame 2 or scroll start/stop.
 */
@Composable
private fun BoxScope.ThreadBottomJumpControlsOverlay(
    threadInstanceKey: String,
    renderPayload: ThreadTimelineSlice,
    listState: ThreadListViewport,
    latestItemIndex: Int,
    initialBottomAnchorReady: Boolean,
    pendingKeyboardBottomAnchor: Boolean,
    allowBottomAutoAnchor: Boolean,
    newerPageCycleActive: Boolean,
    shareSelectionCaptureActive: Boolean,
    conversationUnreadCount: Int,
    agentTypingLineShown: Boolean,
    bottomLineHeight: Dp,
    newMessagesBelowState: MutableState<ThreadNewMessagesBelow>,
    backToBottomInteractionGuardActiveState: State<Boolean>,
    backToBottomLoadingState: State<Boolean>,
    onBackToBottomClick: () -> Unit,
    selectToHere: ThreadShareSelectToHere?,
    selectToHereOrderedIds: List<String>,
    selectToHereVisibleIds: () -> List<String>,
    selectToHerePillDirection: ThreadSelectToHereDirection?,
    nextUnreadThread: ThreadUnreadThreadJump?,
    unreadThreadPill: @Composable (ThreadUnreadThreadJump) -> Unit,
    longMessageCollapseController: RaftLongMessageCollapseController? = null,
    diagnosticsLogger: (String) -> Unit,
) {
    var newMessagesBelow by newMessagesBelowState
    val backToBottomInteractionGuardActive by backToBottomInteractionGuardActiveState
    val backToBottomLoading by backToBottomLoadingState
    val backToBottomViewportSignals by rememberThreadBackToBottomViewportSignals(listState, latestItemIndex)
    val shouldShowBackToBottomButton =
        (renderPayload.messages.isNotEmpty() || renderPayload.canLoadMoreAfter) &&
            shouldShowThreadBackToBottomButton(
                ThreadBackToBottomButtonState(
                    initialBottomAnchorReady = initialBottomAnchorReady,
                    pendingKeyboardBottomAnchor = pendingKeyboardBottomAnchor,
                    bottomAutoAnchorOwnsViewport = allowBottomAutoAnchor,
                    canScrollTowardBottom = backToBottomViewportSignals.canScrollTowardBottom,
                    canonicalTailMissing = renderPayload.canLoadMoreAfter,
                    latestItemOffBottom = backToBottomViewportSignals.latestItemOffBottom
                )
            )
    // One line whenever an input of the "Back to bottom" pill changes (not on every scroll frame),
    // with the raw list position at that moment: reversed lists left the pill on after a local send
    // (HuaTuo, #raft-mobile-reconcile:6dbbf8b9) and the pill's inputs were not logged anywhere.
    val bottomJumpCount =
        threadBottomJumpCount(
            canLoadMoreAfter = renderPayload.canLoadMoreAfter,
            conversationUnreadCount = conversationUnreadCount,
            newMessagesBelow = newMessagesBelow.count,
        )
    val backToBottomPillInputs =
        "visible=$shouldShowBackToBottomButton count=$bottomJumpCount newBelow=${newMessagesBelow.count} " +
            "laidOut=${backToBottomViewportSignals.latestItemLaidOut} " +
            "reverse=${listState.reverse} allow=$allowBottomAutoAnchor " +
            "canScrollForward=${backToBottomViewportSignals.canScrollTowardBottom} " +
            "latestItemOffBottom=${backToBottomViewportSignals.latestItemOffBottom} " +
            "tailMissing=${renderPayload.canLoadMoreAfter} kbd=$pendingKeyboardBottomAnchor " +
            "scrolling=${listState.isScrollInProgress}"
    LaunchedEffect(threadInstanceKey, backToBottomPillInputs) {
        diagnosticsLogger(
            "thread_back_to_bottom_pill $backToBottomPillInputs " +
                "rawFirst=${listState.raw.firstVisibleItemIndex}:${listState.raw.firstVisibleItemScrollOffset} " +
                listState.threadViewportGeometryDiagnostics(latestItemIndex)
        )
    }
    // Web ChatPanel `newMessageCount`: arrivals below while the Back to Bottom pill shows.
    ThreadNewMessagesBelowEffect(
        instanceKey = threadInstanceKey,
        tailSignature = renderPayload.messages.size to renderPayload.messages.lastOrNull()?.id,
        awayFromBottom = shouldShowBackToBottomButton,
        canLoadMoreAfter = renderPayload.canLoadMoreAfter,
        viewportMeasured = backToBottomViewportSignals.latestItemLaidOut,
        current = { newMessagesBelow },
        onChange = { newMessagesBelow = it },
        arrivals = {
            renderPayload.messages.map { message ->
                ThreadJumpArrival(messageId = message.id, countable = !message.hasLocalSendState())
            }
        },
    )
    val backToBottomMounted =
        !shareSelectionCaptureActive &&
            (!newerPageCycleActive || backToBottomInteractionGuardActive) &&
            shouldKeepThreadBackToBottomOverlayMounted(
                shouldShowButton = shouldShowBackToBottomButton,
                interactionGuardActive = backToBottomInteractionGuardActive
            )
    if (backToBottomMounted || nextUnreadThread != null || selectToHerePillDirection != null) {
        val floatStack = LocalThreadComposerFloatStack.current
        val stickyCollapseBarClearance =
            if (!shareSelectionCaptureActive && longMessageCollapseController?.activeStickyCollapseTarget != null) {
                RaftLongMessageCollapseStickyBarHeight
            } else {
                0.dp
            }
        val bottomClearance =
            maxOf(
                if (agentTypingLineShown) bottomLineHeight else 0.dp,
                floatStack?.jumpControlsBottomInset ?: 0.dp,
            ) + stickyCollapseBarClearance
        // Kuikly-era rule kept: the native dispatch capture sits on the pills' ancestor path so
        // a tap on a pill never also starts a gesture on the message row underneath.
        RaftMessageListJumpControls(
            // Sit above whichever floats taller above the composer (bottom status row or floating
            // mention prompt card, slock#19076 / raft-design#1671 / #proj-mobile:#665) so jump
            // pills never get covered; when neither is shown, rest on the list's edge.
            modifier = Modifier.align(Alignment.BottomCenter)
                .raftSafeAreaHorizontalPadding()
                .padding(bottom = bottomClearance)
                .zIndex(ThreadJumpControlsZIndex).raftNativeDispatchCapture(),
        ) {
            // Web BottomJumpControls: first on the controls' line (nearest the edge when stacked).
            if (selectToHere != null && selectToHerePillDirection != null) {
                RaftMessageListJumpPill(
                    text = stringResource(Res.string.thread_select_to_here),
                    icon =
                        if (selectToHerePillDirection == ThreadSelectToHereDirection.Up) RaftGlyph.ArrowUp else RaftGlyph.ArrowDown,
                    onClick = {
                        val selectable = selectToHere.selectableIds
                        threadIdsToViewportEdge(
                            orderedIds = selectToHereOrderedIds,
                            anchorId = selectToHere.anchorId,
                            visibleIds = selectToHereVisibleIds(),
                            isSelectable = { it in selectable },
                        )?.let { range ->
                            diagnosticsLogger(
                                "thread_select_to_here direction=${range.direction} count=${range.ids.size}"
                            )
                            selectToHere.onSelectRange(range.ids, range.edgeId)
                        }
                    },
                )
            }
            if (backToBottomMounted) {
                RaftMessageListJumpPill(
                    text =
                        when {
                            backToBottomLoading -> stringResource(Res.string.thread_jump_latest_loading)
                            bottomJumpCount <= 0 -> stringResource(Res.string.thread_action_back_to_bottom)
                            bottomJumpCount == 1 -> stringResource(Res.string.thread_jump_new_messages_one)
                            else -> stringResource(Res.string.thread_jump_new_messages_many, bottomJumpCount)
                        },
                    onClick = onBackToBottomClick,
                    busy = backToBottomLoading,
                )
            }
            if (nextUnreadThread != null) unreadThreadPill(nextUnreadThread)
        }
    }
}
