package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import build.raft.designsystem.components.RaftLocatedMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The thread list's local-send bottom session, route focused-message session, focused origin
 * correction, inline-search jump and focus-highlight effects of [ThreadMessagesListContent], moved
 * here unchanged and called in the same place. Non-restartable, like [ThreadMessagesListOverlays]:
 * it runs whenever the list's content runs, so effect keys, call order and state reads stay those of
 * the list's content.
 */
@Composable
@NonRestartableComposable
internal fun ThreadMessagesListFocusEffects(
    threadInstanceKey: String,
    renderPayload: ThreadTimelineSlice,
    listState: ThreadListViewport,
    lazyItemCount: Int,
    latestItemIndex: Int,
    latestLocalSendBottomAnchorKey: String?,
    newerPageCycleActive: Boolean,
    focusedMessageTargetSignature: String,
    initialFocusedAnchorIdentity: String?,
    initialFocusedPlacementOwner: ThreadInitialFocusedPlacementOwner,
    inlineSearchVisible: Boolean,
    activeInlineSearchMatch: ThreadInlineSearchMatch?,
    jumpInputs: ThreadJumpInputs,
    imeProgrammaticViewportPolicy: ThreadImeProgrammaticViewportPolicy,
    userScrollGeneration: ThreadUserScrollGeneration,
    currentPayloadState: State<ThreadTimelineSlice>,
    currentLatestItemIndexState: State<Int>,
    currentSparseTopAnchoredState: State<Boolean>,
    dispatchViewportEvent: (LazyViewportEvent) -> Unit,
    awaitViewportCommandSettlement: suspend (LazyViewportCommandId) -> Unit,
    diagnosticsLogger: (String) -> Unit,
    allowBottomAutoAnchorState: MutableState<Boolean>,
    initialBottomAnchorReadyState: MutableState<Boolean>,
    viewportControllerMutableState: State<LazyViewportControllerState>,
    viewportLayoutGenerationState: State<Long>,
    latestLocalSendBottomAnchorActiveKeyState: MutableState<String?>,
    latestLocalSendBottomAnchorStartUserScrollGenerationState: MutableState<Int>,
    activeFocusedMessageIdState: MutableState<String?>,
    liveComposerKeyboardInsetDpState: State<Float>,
    liveBottomAnchorTrailingPaddingPxState: State<Int>,
    focusedAnchorState: ThreadFocusedAnchorState,
    timelinePlacementTracker: ThreadTimelinePlacementTracker,
    outlineOriginJumpRequestState: MutableState<Int>,
) {
    var allowBottomAutoAnchor by allowBottomAutoAnchorState
    var initialBottomAnchorReady by initialBottomAnchorReadyState
    val viewportControllerState by viewportControllerMutableState
    val viewportLayoutGeneration by viewportLayoutGenerationState
    var latestLocalSendBottomAnchorActiveKey by latestLocalSendBottomAnchorActiveKeyState
    var latestLocalSendBottomAnchorStartUserScrollGeneration by latestLocalSendBottomAnchorStartUserScrollGenerationState
    var activeFocusedMessageId by activeFocusedMessageIdState
    val liveComposerKeyboardInsetDp by liveComposerKeyboardInsetDpState
    var consumedFocusedMessageAnchorIdentity by focusedAnchorState::consumedFocusedMessageAnchorIdentity
    var scrollInterruptedFocusedMessageAnchorIdentity by focusedAnchorState::scrollInterruptedFocusedMessageAnchorIdentity
    var focusedAnchorSessionIdentity by focusedAnchorState::focusedAnchorSessionIdentity
    var focusedAnchorSessionElapsedMs by focusedAnchorState::focusedAnchorSessionElapsedMs
    var focusedAnchorSessionReanchors by focusedAnchorState::focusedAnchorSessionReanchors
    var focusedAnchorStartUserScrollGeneration by focusedAnchorState::focusedAnchorStartUserScrollGeneration
    var correctedFocusedOriginIdentity by focusedAnchorState::correctedFocusedOriginIdentity
    var focusedAnchorPlacementState by focusedAnchorState::focusedAnchorPlacementState
    val bottomAnchorFocusedYieldElapsedMs by focusedAnchorState::bottomAnchorFocusedYieldElapsedMs
    val initialInFlightLocalSendKey = remember(threadInstanceKey) { latestLocalSendBottomAnchorKey }
    LaunchedEffect(
        threadInstanceKey,
        latestLocalSendBottomAnchorKey,
        newerPageCycleActive
    ) {
        if (newerPageCycleActive) {
            allowBottomAutoAnchor = false
            return@LaunchedEffect
        }
        if (
            !shouldAnchorLatestLocalSendToBottom(
                latestLocalSendBottomAnchorKey,
                currentLatestItemIndexState.value
            )
        ) {
            return@LaunchedEffect
        }
        if (latestLocalSendBottomAnchorKey != initialInFlightLocalSendKey) {
            listState.noteUserNavigation()
        }
        latestLocalSendBottomAnchorStartUserScrollGeneration = userScrollGeneration.value
        latestLocalSendBottomAnchorActiveKey = latestLocalSendBottomAnchorKey
        allowBottomAutoAnchor = true
        dispatchViewportEvent(
            LazyViewportEvent.FollowLatest(canOverrideUserDragging = false)
        )
    }
    LaunchedEffect(threadInstanceKey, latestLocalSendBottomAnchorActiveKey) {
        val anchorKey = latestLocalSendBottomAnchorActiveKey ?: return@LaunchedEffect
        val startUserScrollGeneration = latestLocalSendBottomAnchorStartUserScrollGeneration
        listState.awaitThreadMessagesLayoutFrame()
        listState.awaitThreadMessagesLayoutStability(currentLatestItemIndexState.value)
        var attempt = 0
        while (true) {
            val isAtBottom =
                listState.isLatestItemAtRenderedBottom(
                    latestItemIndex = currentLatestItemIndexState.value,
                    allowSparseTopFit = currentSparseTopAnchoredState.value,
                )
            val isSending = currentPayloadState.value.hasSendingLocalSendAnchor(anchorKey)
            if (
                !shouldContinueLatestLocalSendBottomAnchor(
                    activeAnchorKey = latestLocalSendBottomAnchorActiveKey,
                    targetAnchorKey = anchorKey,
                    startUserScrollGeneration = startUserScrollGeneration,
                    currentUserScrollGeneration = userScrollGeneration.value,
                    isAtRenderedBottom = isAtBottom,
                    isSendingAnchorVisible = isSending,
                    attempt = attempt,
                )
            ) {
                break
            }
            if (!isAtBottom || attempt < ThreadBottomAnchorMinimumAttempts) {
                if (!isAtBottom && attempt >= ThreadLocalSendBottomAnchorMaxImmediateAttempts) {
                    if (!isSending) break
                    val observedTotalItems = listState.layoutInfo.totalItemsCount
                    val observedLastOffset = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.offset
                    snapshotFlow {
                        val info = listState.layoutInfo
                        info.totalItemsCount != observedTotalItems ||
                            info.visibleItemsInfo.lastOrNull()?.offset != observedLastOffset ||
                            listState.isLatestItemAtRenderedBottom(
                                latestItemIndex = currentLatestItemIndexState.value,
                                allowSparseTopFit = currentSparseTopAnchoredState.value,
                            ) ||
                            !currentPayloadState.value.hasSendingLocalSendAnchor(anchorKey) ||
                            latestLocalSendBottomAnchorActiveKey != anchorKey ||
                            userScrollGeneration.observed != startUserScrollGeneration
                    }.first { it }
                    attempt = 0
                    continue
                }
                dispatchViewportEvent(LazyViewportEvent.ContentMutated(LazyViewportMutation.Append))
                val commandId = viewportControllerState.pendingCommand?.id
                if (commandId != null) {
                    awaitViewportCommandSettlement(commandId)
                }
                awaitNextThreadFrame()
                attempt += 1
            } else {
                // Already anchored at bottom while the local send is still in flight: suspend on
                // snapshot changes instead of polling per vsync so LTPO displays can downclock and
                // headless coroutine tests never hot-spin.
                snapshotFlow {
                    !listState.isLatestItemAtRenderedBottom(
                        latestItemIndex = currentLatestItemIndexState.value,
                        allowSparseTopFit = currentSparseTopAnchoredState.value,
                    ) ||
                        !currentPayloadState.value.hasSendingLocalSendAnchor(anchorKey) ||
                        latestLocalSendBottomAnchorActiveKey != anchorKey ||
                        userScrollGeneration.observed != startUserScrollGeneration
                }.first { it }
            }
        }
        if (latestLocalSendBottomAnchorActiveKey == anchorKey) {
            latestLocalSendBottomAnchorActiveKey = null
        }
    }
    LaunchedEffect(
        threadInstanceKey,
        renderPayload.focusedMessageId,
        renderPayload.focusedMessageRequestNonce,
        focusedMessageTargetSignature,
        lazyItemCount,
        jumpInputs.jumpFocusNonce
    ) {
        val targetMessageId = renderPayload.focusedMessageId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val targetIdentity =
            focusedMessageAnchorIdentity(
                messageId = targetMessageId,
                requestNonce = renderPayload.focusedMessageRequestNonce
            )
        // Task #73: the unread-thread pill's own focus request lands on the parent's replies
        // summary; every other focus (links, search, Activity) keeps the top-aligned placement.
        val basePlacement =
            threadFocusedAnchorBasePlacement(
                requestNonce = renderPayload.focusedMessageRequestNonce,
                unreadThreadJumpFocusNonce = jumpInputs.jumpFocusNonce
            )
        if (
            !shouldRunFocusedMessageAnchor(
                targetIdentity = targetIdentity,
                consumedIdentity = consumedFocusedMessageAnchorIdentity,
                scrollInterruptedIdentity = scrollInterruptedFocusedMessageAnchorIdentity
            )
        ) {
            return@LaunchedEffect
        }
        if (renderPayload.isExplicitOriginFocusTarget(targetMessageId)) {
            consumedFocusedMessageAnchorIdentity = targetIdentity
            timelinePlacementTracker.clear()
            outlineOriginJumpRequestState.value += 1
            return@LaunchedEffect
        }
        val targetIndex = renderPayload.focusedMessageListItemIndex()
        if (targetIndex < 0) {
            timelinePlacementTracker.clear()
            return@LaunchedEffect
        }
        listState.awaitThreadMessagesLayoutFrame()
        if (!listState.canScrollToThreadItem(targetIndex)) {
            return@LaunchedEffect
        }
        // A drag that starts between the guard above and this point must win:
        // programmatic scrollToItem would cancel the gesture (task #554).
        if (listState.isScrollInProgress) {
            scrollInterruptedFocusedMessageAnchorIdentity = targetIdentity
            timelinePlacementTracker.clear()
            return@LaunchedEffect
        }
        activeFocusedMessageId = targetMessageId
        allowBottomAutoAnchor = false
        initialBottomAnchorReady = true
        // task #990 kill-switch: on stop-loss platforms, a focus request
        // arriving after the keyboard is already open never sees a 0->open
        // transition, so the rise-cancel can never fire for it — the initial
        // anchor itself must not dispatch, and with no anchored intent the
        // HeightChange replay has no source. This is a deliberate safe
        // degradation: the request is DROPPED, not deferred — the inset is not
        // among this effect's keys, so closing the keyboard does not rerun it.
        // Platforms that keep ordinary correction skip this gate.
        if (
            suppressFocusAnchorWhileOpen(
                keyboardInsetDp = liveComposerKeyboardInsetDp,
                targetMessageId = targetMessageId,
                policy = imeProgrammaticViewportPolicy,
                log = diagnosticsLogger,
            )
        ) {
            activeFocusedMessageId = null
            timelinePlacementTracker.clear()
            return@LaunchedEffect
        }
        if (
            focusedAnchorPlacementState.identity != targetIdentity ||
            (focusedAnchorPlacementState.placement != LazyViewportAnchorPlacement.RenderedBottom &&
                focusedAnchorPlacementState.placement != basePlacement)
        ) {
            focusedAnchorPlacementState = resetThreadFocusedAnchorPlacement(targetIdentity, basePlacement)
        }
        val targetAnchor = LazyViewportAnchorTarget.Message(targetMessageId)
        val currentVisibleOffset = listState.focusedAnchorTargetOffset(targetIndex)
        if (
            shouldKeepVisibleFocusedAnchorOffset(
                placement = focusedAnchorPlacementState.placement,
                currentVisibleOffset = currentVisibleOffset,
                targetIdentity = targetIdentity,
                sessionIdentity = focusedAnchorSessionIdentity,
                initialPlacementApplied = initialFocusedPlacementOwner.applied,
                initialFocusedIdentity = initialFocusedAnchorIdentity,
            ) && currentVisibleOffset != null
        ) {
            if ((viewportControllerState.intent as? LazyViewportIntent.Anchored)?.target != targetAnchor) {
                dispatchViewportEvent(
                    LazyViewportEvent.Anchor(
                        target = targetAnchor,
                        offset = currentVisibleOffset,
                        layoutGeneration = viewportLayoutGeneration,
                        placement = LazyViewportAnchorPlacement.ExactOffset,
                        fallback = LazyViewportAnchorFallback.Free
                    )
                )
            }
            dispatchViewportEvent(
                LazyViewportEvent.LockAnchorOffset(
                    target = targetAnchor,
                    offset = currentVisibleOffset,
                    layoutGeneration = viewportLayoutGeneration
                )
            )
            val rawInfo = listState.raw.layoutInfo
            timelinePlacementTracker.placeIfAbsent(
                messageId = targetMessageId,
                placement = basePlacement,
                userScrollGeneration = userScrollGeneration.value,
                viewportHeightPx = rawInfo.usableViewportHeightPx(),
                viewportWidthPx = rawInfo.viewportSize.width,
            )
        } else {
            listState.noteDispatchOwner(threadFocusedDispatchOwnerTag(focusedAnchorPlacementState.placement))
            dispatchViewportEvent(
                LazyViewportEvent.Anchor(
                    target = targetAnchor,
                    offset = focusedAnchorPlacementState.offsetPx,
                    layoutGeneration = viewportLayoutGeneration,
                    placement = focusedAnchorPlacementState.placement,
                    renderedTailMessageId =
                        focusedAnchorPlacementState.renderedTailMessageId.takeIf {
                            focusedAnchorPlacementState.identity == targetIdentity &&
                                focusedAnchorPlacementState.placement ==
                                    LazyViewportAnchorPlacement.RenderedBottom
                        },
                    renderedTailAnchorIdentity =
                        focusedAnchorPlacementState.identity.takeIf {
                            it == targetIdentity &&
                                focusedAnchorPlacementState.placement ==
                                    LazyViewportAnchorPlacement.RenderedBottom &&
                                focusedAnchorPlacementState.renderedTailMessageId != null
                        },
                    fallback = LazyViewportAnchorFallback.Free
                )
            )
            val focusCommandId = viewportControllerState.pendingCommand?.id
            if (focusCommandId != null) {
                awaitViewportCommandSettlement(focusCommandId)
            }
            val settledOffset = listState.focusedAnchorTargetOffset(targetIndex)
            if (settledOffset != null && focusedAnchorPlacementState.placement == LazyViewportAnchorPlacement.Focused) {
                dispatchViewportEvent(
                    LazyViewportEvent.LockAnchorOffset(
                        target = targetAnchor,
                        offset = settledOffset,
                        layoutGeneration = viewportLayoutGeneration
                    )
                )
            }
        }
        val didFocus = listState.focusedAnchorTargetOffset(targetIndex) != null
        if (!didFocus) {
            diagnosticsLogger(
                "thread_focused_message_anchor result=scroll_skipped_unmeasured " +
                    "messageId=$targetMessageId targetIndex=$targetIndex"
            )
            activeFocusedMessageId = null
            return@LaunchedEffect
        }
        if (
            focusedAnchorPlacementState.placement == LazyViewportAnchorPlacement.Focused ||
            focusedAnchorPlacementState.placement == LazyViewportAnchorPlacement.FocusedThreadReplies
        ) {
            val rawInfo = listState.raw.layoutInfo
            timelinePlacementTracker.placeIfAbsent(
                messageId = targetMessageId,
                placement = basePlacement,
                userScrollGeneration = userScrollGeneration.value,
                viewportHeightPx = rawInfo.usableViewportHeightPx(),
                viewportWidthPx = rawInfo.viewportSize.width,
            )
        }
        focusedAnchorStartUserScrollGeneration = userScrollGeneration.value
        // task #567 first-principles invariant: once anchored, the target must
        // hold its viewport position until the user scrolls. The list is
        // item-key anchored and the target itself becomes the anchor item
        // after scrollToItem(target, 0), so drift can only come from another
        // scroll actor or an anchor handoff moment — instead of trusting any
        // single culprit fix, watch the position until it is provably quiet
        // (or the cap expires) and silently re-pin on drift. scrollToItem is
        // non-animated: corrections are invisible unless something moved the
        // viewport, in which case they restore what the user was promised.
        if (focusedAnchorSessionIdentity != targetIdentity) {
            correctedFocusedOriginIdentity =
                initialCorrectedFocusedOriginIdentity(
                    targetIdentity = targetIdentity,
                    originStatus = renderPayload.originStatus,
                )
            focusedAnchorSessionIdentity = targetIdentity
            focusedAnchorSessionElapsedMs = 0L
            focusedAnchorSessionReanchors = 0
        }
        var anchoredOffset = listState.focusedAnchorTargetOffset(targetIndex)
        var watchedViewportHeightPx = listState.raw.layoutInfo.usableViewportHeightPx()
        var watchedTrailingPaddingPx = liveBottomAnchorTrailingPaddingPxState.value
        var watchedRePlacementSettledGen = timelinePlacementTracker.rePlacementSettledGeneration
        var watchedOriginCorrectionSettledGen = focusedAnchorState.originCorrectionSettledGeneration
        var quietMs = 0L
        var driftMaxPx = 0
        while (true) {
            delay(FocusedAnchorSessionRecheckIntervalMs)
            focusedAnchorSessionElapsedMs += FocusedAnchorSessionRecheckIntervalMs
            // task #1010: opening the IME hands viewport ownership from the
            // one-shot route focus to the composer. The composer effect marks
            // the identity consumed before it evaluates the inset layout; a
            // suspended focus watcher must observe that retirement before it
            // can re-pin into the shrinking viewport.
            if (consumedFocusedMessageAnchorIdentity == targetIdentity) {
                diagnosticsLogger(
                    "thread_focused_anchor_session outcome=consumed_ime_handoff " +
                        "reanchors=$focusedAnchorSessionReanchors driftMaxPx=$driftMaxPx " +
                        "elapsedMs=$focusedAnchorSessionElapsedMs messageId=$targetMessageId"
                )
                return@LaunchedEffect
            }
            // artin 12-05: when an authorized bottom owner (e.g. ThreadTypingLineEndEffect or
            // bottom system-group expand) hands the viewport to FollowingLatest, retire the
            // focus watcher instead of yanking the bottom message back down into bottom padding.
            if (shouldRetireFocusedAnchorForFollowingLatest(viewportControllerState.intent)) {
                consumedFocusedMessageAnchorIdentity = targetIdentity
                diagnosticsLogger(
                    "thread_focused_anchor_session outcome=consumed_follow_latest " +
                        "reanchors=$focusedAnchorSessionReanchors driftMaxPx=$driftMaxPx " +
                        "elapsedMs=$focusedAnchorSessionElapsedMs messageId=$targetMessageId"
                )
                return@LaunchedEffect
            }
            val currentUserScrollGeneration = userScrollGeneration.value
            val keyboardOpen =
                threadImeOpenSuppressesProgrammaticViewport(
                    keyboardInsetDp = liveComposerKeyboardInsetDp,
                    policy = imeProgrammaticViewportPolicy,
                )
            val userInteracting =
                focusedAnchorSessionUserOverrideActive(
                    startUserScrollGeneration = focusedAnchorStartUserScrollGeneration,
                    currentUserScrollGeneration = currentUserScrollGeneration,
                    targetIdentity = targetIdentity,
                    scrollInterruptedIdentity = scrollInterruptedFocusedMessageAnchorIdentity
                )
            // Always honor user override, keyboard open, and hard cap before any deferral.
            if (!userInteracting && !keyboardOpen && focusedAnchorSessionElapsedMs < FocusedAnchorSessionHardCapMs) {
                if (viewportControllerState.pendingCommand != null) {
                    quietMs = 0L
                    continue
                }
                val currentTrailingPaddingPx = liveBottomAnchorTrailingPaddingPxState.value
                if (currentTrailingPaddingPx != watchedTrailingPaddingPx) {
                    watchedTrailingPaddingPx = currentTrailingPaddingPx
                    if (listState.listEndInView()) {
                        val refreshedOffset = listState.focusedAnchorTargetOffset(targetIndex)
                        anchoredOffset = refreshedOffset
                        val resolvedPlacement =
                            focusedAnchorPlacementForIdentity(
                                targetIdentity = targetIdentity,
                                placementIdentity = focusedAnchorPlacementState.identity,
                                placement = focusedAnchorPlacementState.placement,
                            )
                        if (refreshedOffset != null && resolvedPlacement == LazyViewportAnchorPlacement.Focused) {
                            dispatchViewportEvent(
                                LazyViewportEvent.LockAnchorOffset(
                                    target = targetAnchor,
                                    offset = refreshedOffset,
                                    layoutGeneration = viewportLayoutGeneration,
                                )
                            )
                        }
                        quietMs = 0L
                        continue
                    }
                }
                val currentViewportHeightPx = listState.raw.layoutInfo.usableViewportHeightPx()
                val currentOriginCorrectionSettledGen = focusedAnchorState.originCorrectionSettledGeneration
                if (currentOriginCorrectionSettledGen != watchedOriginCorrectionSettledGen) {
                    anchoredOffset = listState.focusedAnchorTargetOffset(targetIndex)
                    watchedViewportHeightPx = currentViewportHeightPx
                    watchedOriginCorrectionSettledGen = currentOriginCorrectionSettledGen
                    quietMs = 0L
                    continue
                }
                val currentRePlacementSettledGen = timelinePlacementTracker.rePlacementSettledGeneration
                if (currentRePlacementSettledGen != watchedRePlacementSettledGen) {
                    anchoredOffset = listState.focusedAnchorTargetOffset(targetIndex)
                    watchedViewportHeightPx = currentViewportHeightPx
                    watchedRePlacementSettledGen = currentRePlacementSettledGen
                    quietMs = 0L
                    continue
                }
                if (watchedViewportHeightPx > 0 && currentViewportHeightPx > 0 && currentViewportHeightPx != watchedViewportHeightPx) {
                    if (timelinePlacementTracker.current?.messageId == targetMessageId) {
                        // Let ThreadTimelinePlacementResizeEffect re-place the row first; do not
                        // lock anchoredOffset to the un-corrected shifted offset.
                        quietMs = 0L
                        continue
                    }
                    anchoredOffset = listState.focusedAnchorTargetOffset(targetIndex)
                    watchedViewportHeightPx = currentViewportHeightPx
                    quietMs = 0L
                    continue
                }
            }
            val currentOffset = listState.focusedAnchorTargetOffset(targetIndex)
            val rawScrollInProgress = listState.isScrollInProgress
            val explicitInterrupt = scrollInterruptedFocusedMessageAnchorIdentity == targetIdentity
            val action =
                focusedAnchorSessionAction(
                    keyboardOpen = keyboardOpen,
                    userInteracting = userInteracting,
                    drifted = focusedAnchorTargetDrifted(anchoredOffset, currentOffset),
                    quietMs = quietMs,
                    elapsedMs = focusedAnchorSessionElapsedMs
                )
            when (action) {
                FocusedAnchorSessionAction.Interrupt -> {
                    scrollInterruptedFocusedMessageAnchorIdentity = targetIdentity
                    diagnosticsLogger(
                        "thread_focused_anchor_session outcome=interrupted " +
                            "reanchors=$focusedAnchorSessionReanchors driftMaxPx=$driftMaxPx " +
                            "elapsedMs=$focusedAnchorSessionElapsedMs messageId=$targetMessageId " +
                            "rawScrollInProgress=$rawScrollInProgress explicitInterrupt=$explicitInterrupt " +
                            "startUserScrollGeneration=$focusedAnchorStartUserScrollGeneration " +
                            "currentUserScrollGeneration=$currentUserScrollGeneration"
                    )
                    return@LaunchedEffect
                }
                FocusedAnchorSessionAction.Consume -> {
                    consumedFocusedMessageAnchorIdentity = targetIdentity
                    val outcome =
                        if (quietMs >= FocusedAnchorSessionQuietMs) "consumed_quiet" else "consumed_cap"
                    diagnosticsLogger(
                        "thread_focused_anchor_session outcome=$outcome " +
                            "reanchors=$focusedAnchorSessionReanchors driftMaxPx=$driftMaxPx " +
                            "elapsedMs=$focusedAnchorSessionElapsedMs messageId=$targetMessageId"
                    )
                    return@LaunchedEffect
                }
                FocusedAnchorSessionAction.Reanchor -> {
                    focusedAnchorSessionReanchors += 1
                    val driftPx = focusedAnchorDriftMagnitude(anchoredOffset, currentOffset)
                    driftMaxPx = maxOf(driftMaxPx, driftPx)
                    diagnosticsLogger(
                        "thread_focused_anchor_session_drift deltaPx=$driftPx " +
                            "reanchor=$focusedAnchorSessionReanchors targetIndex=$targetIndex " +
                            "originStatus=${renderPayload.originStatus} totalItems=${listState.layoutInfo.totalItemsCount} " +
                            "firstVisible=${listState.firstVisibleItemIndex} messageId=$targetMessageId"
                    )
                    val resolvedPlacement =
                        focusedAnchorPlacementForIdentity(
                            targetIdentity = targetIdentity,
                            placementIdentity = focusedAnchorPlacementState.identity,
                            placement = focusedAnchorPlacementState.placement
                        )
                    val reanchorTarget =
                        resolveThreadFocusedReanchorTarget(
                            anchoredOffset = anchoredOffset,
                            resolvedPlacement = resolvedPlacement,
                            fallbackOffsetPx =
                                focusedAnchorPlacementOffsetForIdentity(
                                    targetIdentity = targetIdentity,
                                    placementIdentity = focusedAnchorPlacementState.identity,
                                    placement = focusedAnchorPlacementState.placement,
                                    placementOffsetPx = focusedAnchorPlacementState.offsetPx
                                ),
                        )
                    listState.noteDispatchOwner(threadFocusedDispatchOwnerTag(resolvedPlacement))
                    dispatchViewportEvent(
                        LazyViewportEvent.Anchor(
                            target = targetAnchor,
                            offset = reanchorTarget.offsetPx,
                            layoutGeneration = viewportLayoutGeneration,
                            placement = reanchorTarget.placement,
                            renderedTailMessageId = focusedAnchorRenderedTailMessageIdForIdentity(
                                targetIdentity = targetIdentity,
                                placementIdentity = focusedAnchorPlacementState.identity,
                                placement = focusedAnchorPlacementState.placement,
                                renderedTailMessageId = focusedAnchorPlacementState.renderedTailMessageId
                            ),
                            renderedTailAnchorIdentity =
                                focusedAnchorPlacementState.identity.takeIf {
                                    it == targetIdentity &&
                                        focusedAnchorPlacementState.placement ==
                                            LazyViewportAnchorPlacement.RenderedBottom &&
                                        focusedAnchorPlacementState.renderedTailMessageId != null
                                },
                            fallback = LazyViewportAnchorFallback.Free
                        )
                    )
                    val reanchorCommandId = viewportControllerState.pendingCommand?.id
                    if (reanchorCommandId != null) {
                        awaitViewportCommandSettlement(reanchorCommandId)
                    }
                    anchoredOffset = listState.focusedAnchorTargetOffset(targetIndex)
                    if (anchoredOffset != null && resolvedPlacement == LazyViewportAnchorPlacement.Focused) {
                        dispatchViewportEvent(
                            LazyViewportEvent.LockAnchorOffset(
                                target = targetAnchor,
                                offset = anchoredOffset,
                                layoutGeneration = viewportLayoutGeneration
                            )
                        )
                    }
                    quietMs = 0L
                }
                FocusedAnchorSessionAction.Continue -> {
                    quietMs += FocusedAnchorSessionRecheckIntervalMs
                }
            }
        }
    }
    LaunchedEffect(
        threadInstanceKey,
        renderPayload.focusedMessageId,
        renderPayload.focusedMessageRequestNonce,
        renderPayload.originStatus,
        renderPayload.originMessage?.id,
        lazyItemCount
    ) {
        val targetMessageId = renderPayload.focusedMessageId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val targetIdentity =
            focusedMessageAnchorIdentity(
                messageId = targetMessageId,
                requestNonce = renderPayload.focusedMessageRequestNonce
            )
        val startUserScrollGeneration = focusedAnchorStartUserScrollGeneration ?: return@LaunchedEffect
        if (
            !shouldCorrectFocusedAnchorAfterOriginHydration(
                originStatus = renderPayload.originStatus,
                targetIdentity = targetIdentity,
                anchoredIdentity = focusedAnchorSessionIdentity,
                correctedIdentity = correctedFocusedOriginIdentity,
                scrollInterruptedIdentity = scrollInterruptedFocusedMessageAnchorIdentity,
                startUserScrollGeneration = startUserScrollGeneration,
                currentUserScrollGeneration = userScrollGeneration.value,
                keyboardOpen =
                    threadImeOpenSuppressesProgrammaticViewport(
                        keyboardInsetDp = liveComposerKeyboardInsetDp,
                        policy = imeProgrammaticViewportPolicy,
                    )
            )
        ) {
            return@LaunchedEffect
        }
        val targetIndex = renderPayload.focusedMessageListItemIndex()
        if (targetIndex < 0) return@LaunchedEffect
        listState.awaitThreadMessagesLayoutFrame()
        listState.awaitThreadMessagesLayoutStability(targetIndex)
        if (
            !shouldCorrectFocusedAnchorAfterOriginHydration(
                originStatus = renderPayload.originStatus,
                targetIdentity = targetIdentity,
                anchoredIdentity = focusedAnchorSessionIdentity,
                correctedIdentity = correctedFocusedOriginIdentity,
                scrollInterruptedIdentity = scrollInterruptedFocusedMessageAnchorIdentity,
                startUserScrollGeneration = startUserScrollGeneration,
                currentUserScrollGeneration = userScrollGeneration.value,
                keyboardOpen =
                    threadImeOpenSuppressesProgrammaticViewport(
                        keyboardInsetDp = liveComposerKeyboardInsetDp,
                        policy = imeProgrammaticViewportPolicy,
                    )
            ) ||
            listState.isScrollInProgress ||
            !listState.canScrollToThreadItem(targetIndex)
        ) {
            return@LaunchedEffect
        }
        correctedFocusedOriginIdentity = targetIdentity
        val originCorrectionPlacement =
            focusedAnchorPlacementForIdentity(
                targetIdentity = targetIdentity,
                placementIdentity = focusedAnchorPlacementState.identity,
                placement = focusedAnchorPlacementState.placement
            )
        listState.noteDispatchOwner(ThreadViewportOwnerTag.OriginCorrection)
        dispatchViewportEvent(
            LazyViewportEvent.Anchor(
                target = LazyViewportAnchorTarget.Message(targetMessageId),
                offset = focusedAnchorPlacementOffsetForIdentity(
                    targetIdentity = targetIdentity,
                    placementIdentity = focusedAnchorPlacementState.identity,
                    placement = focusedAnchorPlacementState.placement,
                    placementOffsetPx = focusedAnchorPlacementState.offsetPx
                ),
                layoutGeneration = viewportLayoutGeneration,
                placement = originCorrectionPlacement,
                renderedTailMessageId = focusedAnchorRenderedTailMessageIdForIdentity(
                    targetIdentity = targetIdentity,
                    placementIdentity = focusedAnchorPlacementState.identity,
                    placement = focusedAnchorPlacementState.placement,
                    renderedTailMessageId = focusedAnchorPlacementState.renderedTailMessageId
                ),
                renderedTailAnchorIdentity =
                    focusedAnchorPlacementState.identity.takeIf {
                        it == targetIdentity &&
                            focusedAnchorPlacementState.placement ==
                                LazyViewportAnchorPlacement.RenderedBottom &&
                            focusedAnchorPlacementState.renderedTailMessageId != null
                    },
                fallback = LazyViewportAnchorFallback.Free
            )
        )
        val correctionCommandId = viewportControllerState.pendingCommand?.id
        if (correctionCommandId != null) {
            awaitViewportCommandSettlement(correctionCommandId)
        }
        val correctedOffset = listState.focusedAnchorTargetOffset(targetIndex)
        if (correctedOffset != null && originCorrectionPlacement == LazyViewportAnchorPlacement.Focused) {
            dispatchViewportEvent(
                LazyViewportEvent.LockAnchorOffset(
                    target = LazyViewportAnchorTarget.Message(targetMessageId),
                    offset = correctedOffset,
                    layoutGeneration = viewportLayoutGeneration
                )
            )
        }
        val corrected = correctedOffset != null
        focusedAnchorState.originCorrectionSettledGeneration += 1
        if (corrected && timelinePlacementTracker.current?.messageId == targetMessageId) {
            val rawInfo = listState.raw.layoutInfo
            timelinePlacementTracker.place(
                messageId = targetMessageId,
                placement = originCorrectionPlacement,
                userScrollGeneration = userScrollGeneration.value,
                viewportHeightPx = rawInfo.usableViewportHeightPx(),
                viewportWidthPx = rawInfo.viewportSize.width,
            )
        }
        diagnosticsLogger(
            "thread_focused_origin_correction result=${if (corrected) "corrected" else "skipped_unmeasured"} " +
                "messageId=$targetMessageId targetIndex=$targetIndex originStatus=${renderPayload.originStatus} " +
                "userScrollGeneration=${userScrollGeneration.value}"
        )
    }
    LaunchedEffect(threadInstanceKey, inlineSearchVisible, activeInlineSearchMatch) {
        val match = activeInlineSearchMatch ?: return@LaunchedEffect
        if (!inlineSearchVisible) return@LaunchedEffect
        listState.awaitThreadMessagesLayoutFrame()
        if (!listState.canScrollToThreadItem(match.listItemIndex)) {
            return@LaunchedEffect
        }
        val startUserScrollGen = userScrollGeneration.value
        allowBottomAutoAnchor = false
        initialBottomAnchorReady = true
        listState.noteUserNavigation()
        dispatchViewportEvent(
            LazyViewportEvent.Anchor(
                target = LazyViewportAnchorTarget.Message(match.messageId),
                offset = 0,
                layoutGeneration = viewportLayoutGeneration,
                fallback = LazyViewportAnchorFallback.Free
            )
        )
        val searchCommandId = viewportControllerState.pendingCommand?.id
        if (searchCommandId != null) {
            awaitViewportCommandSettlement(searchCommandId)
        }
        if (
            userScrollGeneration.value == startUserScrollGen &&
            !listState.isScrollInProgress &&
            viewportControllerState.intent != LazyViewportIntent.UserDragging &&
            liveComposerKeyboardInsetDp <= 0f
        ) {
            val rawInfo = listState.raw.layoutInfo
            timelinePlacementTracker.place(
                messageId = match.messageId,
                placement = LazyViewportAnchorPlacement.Focused,
                userScrollGeneration = startUserScrollGen,
                viewportHeightPx = rawInfo.usableViewportHeightPx(),
                viewportWidthPx = rawInfo.viewportSize.width,
            )
        }
    }
    LaunchedEffect(threadInstanceKey, activeFocusedMessageId) {
        val highlightedMessageId = activeFocusedMessageId ?: return@LaunchedEffect
        delay(ThreadFocusedMessageHighlightDurationMs)
        if (activeFocusedMessageId == highlightedMessageId) {
            activeFocusedMessageId = null
        }
    }
    ThreadFocusedTailFollowEffect(
        threadInstanceKey = threadInstanceKey,
        renderPayload = renderPayload,
        listState = listState,
        controllerState = viewportControllerMutableState,
        focusedAnchorState = focusedAnchorState,
        userScrollGeneration = userScrollGeneration,
        sparseTopAnchoredState = currentSparseTopAnchoredState,
        newerPageCycleActive = newerPageCycleActive,
        dispatchViewportEvent = dispatchViewportEvent,
        diagnosticsLogger = diagnosticsLogger,
    )
}

// raft-ui located highlight (0.22.1 #719): the jumped-to row is located for LOCATED_MS.
private const val ThreadFocusedMessageHighlightDurationMs = RaftLocatedMillis.toLong()
private const val ThreadLocalSendBottomAnchorMaxImmediateAttempts = 12

internal fun shouldRetireFocusedAnchorForFollowingLatest(intent: LazyViewportIntent): Boolean =
    intent == LazyViewportIntent.FollowingLatest
