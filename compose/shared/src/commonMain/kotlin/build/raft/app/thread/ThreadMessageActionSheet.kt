package build.raft.app.thread

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftBackHandler
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftNativeSelectableText
import build.raft.app.RaftNativeTextSelection
import build.raft.app.ThreadComposerQuoteInsert
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.data.AgentContextViewMenuEntryState
import build.raft.app.emoji.RaftEmojiCatalog
import build.raft.app.resources.*
import build.raft.designsystem.components.LocalRaftDrawerChrome
import build.raft.designsystem.components.RaftBackButton
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.RaftDrawer
import build.raft.designsystem.components.RaftDrawerChrome
import build.raft.designsystem.components.RaftDrawerDetent
import build.raft.designsystem.components.RaftDrawerState
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.raftDrawerDragArea
import build.raft.designsystem.components.raftDrawerNestedScroll
import build.raft.designsystem.haptics.RaftHaptics
import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftMenuMetrics
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.components.collectIsPressedAsStateDirect
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * #proj-mobile:#425 / #proj-mobile:#462 / #28: the touch message action sheet, web
 * MessageActionSheet (botiverse/slock #17495) on the design system's [RaftDrawer]:
 *
 * - Two detents as the web's (messageActionSheetModel.ts, slock #17990): Compact, where it opens,
 *   at the actions' own height ([threadMessageSheetCompactPx]: a short menu hugs its rows, a long
 *   one stops under 66% of the window at the middle of the last row whose middle fits, and
 *   drags up), and 82% ([ThreadMessageSheetDetent.Full], the drawer's own height). The actions
 *   are measured in the first frame, before the slide-in starts, so the sheet slides straight up
 *   to its fitted Compact (slock #17998); until then Compact is the 66% cap. The grab handle, the quick reactions row and a sub-page's head drag it; the
 *   actions list hands a drag to it ([raftDrawerNestedScroll]); it settles, closes and moves as
 *   every [RaftDrawer] (240ms `ease-slide`, no haptics on a detent change).
 * - Morphs in place between [ThreadMessageSheetMode.Actions], [ThreadMessageSheetMode.SelectText]
 *   (native TextView/UITextView handles with reactive selection buttons) and
 *   [ThreadMessageSheetMode.EmojiPicker] without stacking a second sheet. As on the web, a sub-page
 *   keeps the sheet at its full height (its only detent, so its Copy / Quote footer never slips
 *   under the window's edge), and going back returns to the detent the actions were at. The
 *   Select Text page's text view scrolls itself in the room under its head (#proj-mobile:#731:
 *   the handles autoscroll it at its edges), so there only the head and the grab handle drag the
 *   sheet. System Back steps back from a sub-page (and out of the inline delete confirmation) before it closes.
 * - Action rows show their press on touch-down (no 100ms scroll delay). A tapped row ticks a light
 *   haptic and keeps its press until the sheet is gone; its action waits
 *   [ThreadMessageSheetTapConfirmMillis] (75ms), then runs and the sheet closes (web
 *   `MESSAGE_ACTION_SHEET_TAP_CONFIRM_MS`, slock #17990). It runs at once with reduced motion, for
 *   the rows that put the caret in a field (Reply, Quote, Create task, Edit) and for the rows that
 *   change the sheet in place (Select text, Delete's confirmation). The first tap wins, and a
 *   dismissal during the wait drops the action.
 */

internal const val ThreadMessageActionSheetSurfaceTag = "thread_message_action_sheet_surface"
internal const val ThreadMessageActionSheetTag = "thread_message_action_sheet"
internal const val ThreadMessageActionSheetSelectTextTag = "thread_message_action_sheet_select_text"
internal const val ThreadMessageActionSheetEmojiPickerTag = "thread_message_action_sheet_emoji_picker"

/** Exposed in semantics so UI tests can verify immediate touch-down press highlight state. */
internal val ThreadMessageSheetRowPressedKey = SemanticsPropertyKey<Boolean>("ThreadMessageSheetRowPressed")

/** Whether the message action menu should present as the touch multi-detent bottom sheet. */
internal fun threadMessageUsesBottomSheet(
    wide: Boolean,
    coarsePointer: Boolean,
    fromLongPress: Boolean,
): Boolean = !wide || coarsePointer || fromLongPress

/** web `MESSAGE_ACTION_SHEET_COMPACT_MAX_FRACTION`: the highest a Compact sheet opens. */
internal const val ThreadMessageSheetCompactMaxFraction = 0.66f

/** web `MESSAGE_ACTION_SHEET_TAP_CONFIRM_MS`: how long a tapped row shows its press before its action runs. */
internal const val ThreadMessageSheetTapConfirmMillis = 75L

/**
 * The sheet's heights (web `MESSAGE_ACTION_SHEET_SNAP_POINTS`): Compact is fitted to the actions
 * once they are measured ([threadMessageSheetCompactPx]); [detent] here is Compact's before that,
 * the 66% cap. Full is the drawer's own 82%.
 */
internal enum class ThreadMessageSheetDetent(val detent: RaftDrawerDetent) {
    Compact(RaftDrawerDetent.Fraction(ThreadMessageSheetCompactMaxFraction)),
    Full(RaftDrawerDetent.Default),
}

/** The actions' detents before they are measured (web `MESSAGE_ACTION_SHEET_SNAP_POINTS`). */
internal val ThreadMessageSheetActionsDetents: List<RaftDrawerDetent> = ThreadMessageSheetDetent.entries.map { it.detent }

/**
 * web `messageActionSheetCompactSnapPoint`: Compact's height in px for actions that end
 * [contentPx] below the sheet's top (the grab handle, the rows, the list's padding and the bottom
 * safe area) with rows whose middles are [rowMidsPx] (plus the safe area), in a window
 * [windowPx] tall. Actions that fit under 66% of the window show whole, at their own height; a
 * longer list stops at the middle of the last row whose middle fits under the cap, so the half
 * row says there is more. Null until measured: Compact is then the cap itself.
 */
internal fun threadMessageSheetCompactPx(contentPx: Float, rowMidsPx: List<Float>, windowPx: Float): Float? {
    if (contentPx <= 0f || windowPx <= 0f) return null
    val capPx = kotlin.math.floor(windowPx * ThreadMessageSheetCompactMaxFraction)
    if (contentPx <= capPx) return kotlin.math.ceil(contentPx)
    val halfRow = rowMidsPx.lastOrNull { it <= capPx }
    return kotlin.math.floor(halfRow ?: capPx)
}

/** A sub-page's one detent (web `MESSAGE_ACTION_SHEET_SUBVIEW_SNAP_POINTS`). */
internal val ThreadMessageSheetSubPageDetents: List<RaftDrawerDetent> = listOf(ThreadMessageSheetDetent.Full.detent)

internal enum class ThreadMessageSheetMode {
    Actions,
    SelectText,
    EmojiPicker,
}

private val SheetReactionRowHeight = 44.dp
private val SheetReactionRowVerticalPadding = 4.dp
private val SheetListVerticalPadding = 4.dp
private val SheetListHorizontalPadding = 8.dp

/** web `ListRow variant="entry"`: 12dp, a 22dp line, 12dp; its icon is `size-4.5`. */
private val SheetActionRowHeight = 46.dp
private val SheetActionRowIconSize = 18.dp
private val SheetListBottomSpacer = 12.dp

/**
 * Tracks touch-down immediately on [PointerEventPass.Initial] without consuming pointer events,
 * bypassing the 100ms [androidx.compose.foundation.clickable] delay inside `verticalScroll`.
 * Clears immediately once the pointer moves past `touchSlop`, exits the row, or releases/cancels
 * so scrolling or dragging the sheet never leaves a row stuck highlighted.
 */
private fun Modifier.threadMessageSheetImmediatePress(
    enabled: Boolean,
    onPressedChange: (Boolean) -> Unit,
): Modifier =
    pointerInput(enabled) {
        if (!enabled) {
            onPressedChange(false)
            return@pointerInput
        }
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!enabled) return@awaitEachGesture
            onPressedChange(true)
            val downId = down.id
            val downPosition = down.position
            var pressed = true
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == downId }
                    if (change == null || !change.pressed) {
                        break
                    }
                    if (pressed) {
                        val distance = (change.position - downPosition).getDistance()
                        val outside =
                            change.position.x < 0f ||
                                change.position.y < 0f ||
                                change.position.x > size.width.toFloat() ||
                                change.position.y > size.height.toFloat()
                        if (distance > touchSlop || outside) {
                            pressed = false
                            onPressedChange(false)
                        }
                    }
                }
            } finally {
                onPressedChange(false)
            }
        }
    }

/**
 * Touch-responsive wrapper around [RaftMenuItem] inside [ThreadMessageActionSheet], aligned with
 * Material Design 3 State Layer / Apple HIG action-sheet rows:
 * - Shows an immediate frame-0 background highlight (`brandSoft`, matching [RaftMenuItem]'s
 *   `RaftHoverTier.Highlight`) on touch-down without waiting for Compose's 100ms scroll delay.
 * - Uses zero row scaling; [held] keeps the press through the sheet's 75ms tap confirmation.
 * - Leaves [RaftMenuItem] as the sole clickable semantics node.
 */
@Composable
private fun ThreadMessageSheetActionRow(
    text: String,
    icon: RaftLucideIconName,
    enabled: Boolean,
    pressTrackingEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    trailingLoading: Boolean = false,
    /** The row's tap is being confirmed: it keeps its press until the sheet is gone. */
    held: Boolean = false,
) {
    val colors = RaftTheme.colors
    val interactionSource = rememberRaftInteractionSource()
    val clickablePressed by interactionSource.collectIsPressedAsStateDirect()
    var touchPressed by remember { mutableStateOf(false) }
    LaunchedEffect(pressTrackingEnabled) {
        if (!pressTrackingEnabled) touchPressed = false
    }
    val visuallyPressed = enabled && (touchPressed || held)
    val itemRadius = RaftMenuMetrics.ItemRadius
    RaftMenuItem(
        text = text,
        onClick = { if (enabled) onClick() },
        modifier =
            modifier
                .padding(horizontal = SheetListHorizontalPadding)
                .semantics { this[ThreadMessageSheetRowPressedKey] = visuallyPressed }
                .threadMessageSheetImmediatePress(
                    enabled = pressTrackingEnabled,
                    onPressedChange = { touchPressed = it },
                )
                .drawBehind {
                    // Paint only during the 0..100ms window before RaftMenuItem's clickable press
                    // overlay activates, avoiding double-stacked translucent brandSoft in dark themes.
                    if (visuallyPressed && !clickablePressed) {
                        drawRoundRect(
                            color = colors.brandSoft,
                            cornerRadius = CornerRadius(itemRadius.toPx()),
                        )
                    }
                },
        enabled = enabled,
        interactionSource = interactionSource,
        leadingIcon = { RaftSlotIcon(icon) },
        trailingIcon =
            if (trailingLoading) {
                { RaftSpinner(size = RaftSpinnerSize.Xs) }
            } else {
                null
            },
        description = description,
        minHeight = SheetActionRowHeight,
        iconSize = SheetActionRowIconSize,
    )
}

/** Snapshots [selection] on pointer down before buttons take focus, matching [ThreadMessageSelectTextSheet]. */
private fun Modifier.sheetSelectTextPressSnapshot(
    press: ThreadSelectTextPressSelection,
    selection: RaftNativeTextSelection,
): Modifier =
    pointerInput(press, selection) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            press.onPress(selection.selectedText())
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
            press.onGestureEnd()
        }
    }

@Composable
internal fun ThreadMessageActionSheet(
    message: RaftThreadMessageItem,
    replyMetadata: ThreadReplyMetadata,
    messageBodyTextStyle: TextStyle,
    showReplyAction: Boolean,
    showSaveAction: Boolean,
    showFollowAction: Boolean = true,
    showTaskStatusAction: Boolean,
    showConvertToTaskAction: Boolean,
    createTaskFromMessage: Boolean = false,
    showReactionActions: Boolean,
    showCopyLinkAction: Boolean,
    showShareMessagesAction: Boolean,
    showCancelAction: Boolean,
    showDeleteAction: Boolean,
    showTranslateAction: Boolean = false,
    translatePending: Boolean = false,
    showForwardAction: Boolean = false,
    showAddReactionAction: Boolean = true,
    showMarkThreadUnreadAction: Boolean = false,
    onDismiss: () -> Unit,
    onCopyLink: () -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onCopyCustomText: (String) -> Unit,
    onShareMessages: () -> Unit,
    onSave: () -> Unit,
    onFollowThread: () -> Unit,
    onUnfollowThread: (String) -> Unit,
    onReact: (String) -> Unit,
    onTaskStatusChange: (String) -> Unit,
    onConvertToTask: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onTranslate: () -> Unit = {},
    onForward: () -> Unit = {},
    onMarkThreadUnread: () -> Unit = {},
    onCopySelection: (() -> Unit)? = null,
    onDownloadVideo: (() -> Unit)? = null,
    onQuoteChosen: () -> Unit = {},
    onSelectTextOpened: () -> Unit = {},
    onEmojiPickerOpened: () -> Unit = {},
    link: ThreadMessageLinkMenuSection? = null,
    viewContextState: AgentContextViewMenuEntryState = AgentContextViewMenuEntryState.Hidden,
    onViewContext: () -> Unit = {},
    onRetryViewContext: () -> Unit = {},
    followTarget: ThreadMessageMenuFollowTarget? = null,
    /** Edit / Delete of a sent message (`message_edit_delete_v0`); null hides each. */
    onEditMessage: (() -> Unit)? = null,
    onDeleteMessage: (() -> Unit)? = null,
    initialMode: ThreadMessageSheetMode = ThreadMessageSheetMode.Actions,
    initialDetent: ThreadMessageSheetDetent = ThreadMessageSheetDetent.Compact,
    /** Where the sheet's one buzz (Copy's result) plays; tests pass a recorder. */
    haptics: RaftHaptics = rememberRaftHaptics(),
) {
    val reactionAtlasImage = LocalThreadReactionAtlasImage.current
    val selectionHost = LocalThreadInPlaceTextSelectionHost.current
    val quoteIntoComposer = selectionHost?.quoteIntoComposer
    val insertQuoteIntoComposer = selectionHost?.insertQuoteIntoComposer
    val authorDisplayName = message.localizedAuthorName()
    val hydratedBody = rememberHydratedMessageBody(message)
    val menuPendingQuote =
        if (insertQuoteIntoComposer != null || quoteIntoComposer != null) {
            threadMessageMenuPendingQuote(message, authorDisplayName, resolvedBody = hydratedBody)
        } else {
            null
        }
    val emojiPickerPreferences = rememberRaftEmojiPickerPreferences()
    val sheetState =
        remember(message.id) {
            if (initialMode == ThreadMessageSheetMode.Actions) {
                RaftDrawerState(ThreadMessageSheetActionsDetents, initialDetent.detent)
            } else {
                RaftDrawerState(ThreadMessageSheetSubPageDetents, ThreadMessageSheetDetent.Full.detent)
            }
        }
    // Compact as fitted to the actions (web `compactSnapPoint`); the 66% cap until measured.
    var compactDetent by remember(message.id) { mutableStateOf(ThreadMessageSheetDetent.Compact.detent) }
    // Whether the actions were at Full, to go back to from a sub-page (web `actionsDetent`).
    var actionsAtFull by remember(message.id) { mutableStateOf(initialDetent == ThreadMessageSheetDetent.Full) }
    // Back, a scrim tap and a drag down slide the sheet away first; it is gone ([onDismiss]) after.
    var visible by remember(message.id) { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    var mode by remember(message.id) { mutableStateOf(initialMode) }
    var confirmDeleteLocal by remember(message.id) { mutableStateOf(false) }
    var dismissActionDispatched by remember(message.id) { mutableStateOf(false) }
    // Select Text with text selected: a drag down (the head, the handle, the text at its top) must
    // not close the sheet and throw the selection away; ×, Back and the scrim still do (#225).
    var selectTextHasSelection by remember(message.id) { mutableStateOf(false) }

    val currentOnSelectTextOpened by rememberUpdatedState(onSelectTextOpened)
    val currentOnEmojiPickerOpened by rememberUpdatedState(onEmojiPickerOpened)

    // A sub-page keeps the sheet at its full height, its one detent (web `MESSAGE_ACTION_SHEET_SUBVIEW_SNAP_POINTS`).
    val openSubPage: (ThreadMessageSheetMode) -> Unit =
        remember(message.id, sheetState, scope) {
            { subPage ->
                if (mode == ThreadMessageSheetMode.Actions) actionsAtFull = sheetState.detent == ThreadMessageSheetDetent.Full.detent
                mode = subPage
                sheetState.updateDetents(ThreadMessageSheetSubPageDetents)
                scope.launch { sheetState.animateTo(ThreadMessageSheetDetent.Full.detent) }
            }
        }
    val openSelectText: () -> Unit =
        remember(openSubPage) {
            {
                currentOnSelectTextOpened()
                openSubPage(ThreadMessageSheetMode.SelectText)
            }
        }
    val openEmojiPicker: () -> Unit =
        remember(openSubPage) {
            {
                currentOnEmojiPickerOpened()
                openSubPage(ThreadMessageSheetMode.EmojiPicker)
            }
        }
    val openInlineDeleteConfirm: () -> Unit =
        remember(message.id) {
            { confirmDeleteLocal = true }
        }
    val returnToActions: () -> Unit =
        remember(message.id, sheetState, scope) {
            {
                mode = ThreadMessageSheetMode.Actions
                sheetState.updateDetents(listOf(compactDetent, ThreadMessageSheetDetent.Full.detent))
                scope.launch { sheetState.animateTo(if (actionsAtFull) ThreadMessageSheetDetent.Full.detent else compactDetent) }
            }
        }

    val actions =
        remember(
            message,
            hydratedBody,
            replyMetadata,
            showReplyAction,
            showSaveAction,
            showFollowAction,
            showTaskStatusAction,
            showConvertToTaskAction,
            createTaskFromMessage,
            showCopyLinkAction,
            showShareMessagesAction,
            showCancelAction,
            showDeleteAction,
            showTranslateAction,
            translatePending,
            showForwardAction,
            showMarkThreadUnreadAction,
            onReply,
            onCopyLink,
            onCopy,
            onShareMessages,
            onSave,
            onFollowThread,
            onUnfollowThread,
            onTaskStatusChange,
            onConvertToTask,
            onCancel,
            onTranslate,
            onForward,
            onMarkThreadUnread,
            onCopySelection,
            onDownloadVideo,
            link != null,
            menuPendingQuote,
            insertQuoteIntoComposer,
            quoteIntoComposer,
            onQuoteChosen,
            onDismiss,
            viewContextState,
            onViewContext,
            onRetryViewContext,
            followTarget,
            onEditMessage != null,
            onDeleteMessage != null,
            openSelectText,
            openInlineDeleteConfirm,
        ) {
            threadMessageMenuActions(
                message = message,
                replyMetadata = replyMetadata,
                showReplyAction = showReplyAction,
                showSaveAction = showSaveAction,
                showFollowAction = showFollowAction,
                showTaskStatusAction = showTaskStatusAction,
                showConvertToTaskAction = showConvertToTaskAction,
                createTaskFromMessage = createTaskFromMessage,
                showCopyLinkAction = showCopyLinkAction,
                showShareMessagesAction = showShareMessagesAction,
                showCancelAction = showCancelAction,
                showDeleteAction = showDeleteAction,
                showTranslateAction = showTranslateAction,
                translatePending = translatePending,
                showForwardAction = showForwardAction,
                showMarkThreadUnreadAction = showMarkThreadUnreadAction,
                onCopySelection = onCopySelection,
                linkSection = link != null,
                onReply = onReply,
                onCopyLink = onCopyLink,
                onCopy = onCopy,
                // Morph in-place inside the same bottom sheet (zero double-sheet stacking).
                onSelectText = openSelectText,
                onShareMessages = onShareMessages,
                onSave = onSave,
                onFollowThread = onFollowThread,
                onUnfollowThread = onUnfollowThread,
                onTaskStatusChange = onTaskStatusChange,
                onConvertToTask = onConvertToTask,
                onCancel = onCancel,
                // Local failed send delete asks inline inside this sheet before removing.
                onDelete = openInlineDeleteConfirm,
                onTranslate = onTranslate,
                onForward = onForward,
                onMarkThreadUnread = onMarkThreadUnread,
                onDownloadVideo = onDownloadVideo,
                showQuoteAction = menuPendingQuote != null,
                onQuote = {
                    if (menuPendingQuote != null) {
                        onQuoteChosen()
                        onDismiss()
                        val insert =
                            ThreadComposerQuoteInsert(
                                quote = menuPendingQuote,
                                fallbackMarkdown = formatThreadMessageQuote(menuPendingQuote.excerpt),
                            )
                        if (insertQuoteIntoComposer != null) {
                            insertQuoteIntoComposer(insert)
                        } else {
                            threadMessageMenuQuote(message, resolvedBody = hydratedBody)?.let { quoteIntoComposer?.invoke(it) }
                        }
                    }
                },
                viewContextState = viewContextState,
                onViewContext = onViewContext,
                onRetryViewContext = onRetryViewContext,
                followTarget = followTarget,
                onEditMessage = onEditMessage,
                onDeleteMessage = onDeleteMessage,
            )
        }

    val showAddReaction = showReactionActions && showAddReactionAction

    RaftDesignSystemTheme {
        // Choosing a menu item doesn't vibrate (the long press that opened the sheet did), apart
        // from Copy: result(true) as "Copied" appears, on the frame the copy runs. A reaction's tick
        // is the business layer's, as its pill pops (ThreadBusinessHaptics).
        // https://raft-design.botiverse.build/design/foundations/haptics#where-raft-vibrates

        val reducedMotion = rememberRaftReducedMotion()
        // The row whose tap is being confirmed (web `heldRow`): it keeps its press until the sheet is gone.
        var heldRow by remember(message.id) { mutableStateOf<Any?>(null) }
        val holdJob = remember(message.id) { arrayOfNulls<Job>(1) }
        DisposableEffect(message.id) { onDispose { holdJob[0]?.cancel() } }
        // A dismissal during the wait (a drag down, the scrim, Back) drops the action.
        LaunchedEffect(visible) { if (!visible) holdJob[0]?.cancel() }

        /**
         * Runs a sheet action once (web `commitAction`); the first tap wins. A tapped [row] that
         * closes the sheet holds its press and runs [action] after [ThreadMessageSheetTapConfirmMillis],
         * unless [immediate] (it puts the caret in a field: the keyboard comes with the tap) or
         * the reader asked for less motion.
         */
        fun triggerSheetAction(
            dismissOnSelect: Boolean,
            staysInSheet: Boolean,
            action: () -> Unit,
            row: Any? = null,
            immediate: Boolean = false,
            copies: Boolean = false,
        ) {
            if (dismissActionDispatched) return
            val marksDismiss = dismissOnSelect && !staysInSheet
            if (marksDismiss) {
                dismissActionDispatched = true
            }
            val run = {
                try {
                    action()
                    if (copies) haptics.result(true)
                } catch (t: Throwable) {
                    if (marksDismiss) {
                        dismissActionDispatched = false
                    }
                    heldRow = null
                    throw t
                }
            }
            if (row == null || !marksDismiss || immediate || reducedMotion) {
                run()
                return
            }
            heldRow = row
            holdJob[0] =
                scope.launch {
                    delay(ThreadMessageSheetTapConfirmMillis)
                    if (visible) run()
                }
        }

        // The actions as laid out (web `measureActions`), to fit Compact to them.
        val fit = remember(message.id) { ThreadMessageSheetFitProbe() }
        val density = LocalDensity.current
        val refit: (RaftDrawerChrome) -> Unit = { chrome ->
            val px = fit.measure(chrome)?.let { (contentPx, mids) -> threadMessageSheetCompactPx(contentPx, mids, sheetState.windowHeightPx) }
            if (px != null) {
                val next = RaftDrawerDetent.Height(with(density) { px.toDp() })
                if (next != compactDetent) {
                    val previous = compactDetent
                    compactDetent = next
                    if (mode == ThreadMessageSheetMode.Actions) {
                        val atCompact = sheetState.detent == previous
                        sheetState.updateDetents(listOf(next, ThreadMessageSheetDetent.Full.detent))
                        if (atCompact) sheetState.snapTo(next)
                    }
                }
            }
        }

        val currentOnDismiss by rememberUpdatedState(onDismiss)
        RaftDrawer(
            onDismissRequest = { visible = false },
            modifier = Modifier.testTag(ThreadMessageActionSheetSurfaceTag),
            visible = visible,
            onHidden = { currentOnDismiss() },
            state = sheetState,
            keepsHostKeyboard = mode == ThreadMessageSheetMode.Actions,
            dismissByDragEnabled = threadMessageSheetDismissByDrag(mode, selectTextHasSelection),
        ) {
            ThreadSheetWindowImePolicy(keepsHostKeyboard = mode == ThreadMessageSheetMode.Actions)
            // Composed in the drawer's window, before its own Back (which closes it): a sub-page
            // steps back to the actions, the inline delete confirmation is cancelled (Hands 2f6f6b46).
            RaftBackHandler(
                enabled = visible && (mode != ThreadMessageSheetMode.Actions || confirmDeleteLocal),
                label = "thread-message-action-sheet",
            ) {
                if (mode != ThreadMessageSheetMode.Actions) returnToActions() else confirmDeleteLocal = false
            }
            when (mode) {
                ThreadMessageSheetMode.Actions -> {
                    val chrome = LocalRaftDrawerChrome.current
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .onGloballyPositioned {
                                    fit.outer = it
                                    refit(chrome)
                                }
                                .testTag(ThreadMessageActionSheetTag),
                    ) {
                        if (showReactionActions) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .raftDrawerDragArea()
                                        .padding(horizontal = 8.dp, vertical = SheetReactionRowVerticalPadding),
                            ) {
                                ThreadMessageReactionRow(
                                    reactionAtlasImage = reactionAtlasImage,
                                    onReact = { emoji ->
                                        triggerSheetAction(
                                            dismissOnSelect = true,
                                            staysInSheet = false,
                                            action = { onReact(emoji) },
                                        )
                                    },
                                    rowHeight = SheetReactionRowHeight,
                                    buttonSize = 36.dp,
                                    glyphSize = 22.dp,
                                    horizontalPadding = 4.dp,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    onAddReaction =
                                        if (showAddReaction) {
                                            {
                                                if (!dismissActionDispatched) {
                                                    openEmojiPicker()
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                )
                            }
                            RaftMenuSeparator()
                        }
                        val scrollState = rememberScrollState()
                        fit.scroll = scrollState
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f, fill = false)
                                    .fillMaxWidth()
                                    .raftDrawerNestedScroll()
                                    .verticalScroll(scrollState)
                                    .onGloballyPositioned {
                                        fit.list = it
                                        refit(chrome)
                                    }
                                    // The lines run edge to edge, so each row brings the list's side padding.
                                    .padding(vertical = SheetListVerticalPadding),
                        ) {
                            if (confirmDeleteLocal) {
                                ThreadMessageSheetInlineDeleteConfirm(
                                    onCancel = { confirmDeleteLocal = false },
                                    onConfirmDelete = {
                                        triggerSheetAction(
                                            dismissOnSelect = true,
                                            staysInSheet = false,
                                            action = onDelete,
                                        )
                                    },
                                )
                                RaftMenuSeparator()
                            }
                            if (link != null) {
                                ThreadMessageLinkMenuUrl(link.url, Modifier.padding(horizontal = SheetListHorizontalPadding))
                                link.items.forEachIndexed { index, item ->
                                    val rowKey = "link-$index"
                                    ThreadMessageSheetActionRow(
                                        text = stringResource(item.action.label()),
                                        icon = item.action.icon(),
                                        enabled = true,
                                        pressTrackingEnabled = !dismissActionDispatched,
                                        onClick = {
                                            triggerSheetAction(
                                                dismissOnSelect = true,
                                                staysInSheet = false,
                                                action = item.onClick,
                                                row = rowKey,
                                                copies = item.action == ThreadMessageLinkMenuAction.CopyLink,
                                            )
                                        },
                                        modifier = Modifier.onGloballyPositioned { fit.rows[rowKey] = it },
                                        held = heldRow == rowKey,
                                    )
                                }
                                if (actions.isNotEmpty()) {
                                    RaftMenuSeparator()
                                }
                            }
                            actions.forEachIndexed { index, action ->
                                val showDivider = index > 0 && actions[index - 1].group != action.group
                                if (showDivider) {
                                    RaftMenuSeparator()
                                }
                                val staysInSheet =
                                    !action.dismissOnSelect ||
                                        action.onClick === openSelectText ||
                                        action.onClick === openInlineDeleteConfirm
                                val rowKey = "action-$index"
                                // web `focusesField`: these put the caret in a field, and the keyboard
                                // comes only with a focus made in the tap itself.
                                val focusesField =
                                    action.onClick === onReply ||
                                        action.onClick === onConvertToTask ||
                                        action.onClick === onEditMessage ||
                                        action.icon == RaftLucideIconName.TextQuote
                                ThreadMessageSheetActionRow(
                                    text = action.label.localized(),
                                    icon = action.icon,
                                    enabled = action.enabled,
                                    pressTrackingEnabled = action.enabled && !dismissActionDispatched,
                                    onClick = {
                                        triggerSheetAction(
                                            dismissOnSelect = action.dismissOnSelect,
                                            staysInSheet = staysInSheet,
                                            action = action.onClick,
                                            row = rowKey,
                                            immediate = focusesField,
                                            copies =
                                                action.onClick === onCopy ||
                                                    action.onClick === onCopyLink ||
                                                    action.onClick === onCopySelection,
                                        )
                                    },
                                    modifier =
                                        Modifier.onGloballyPositioned { fit.rows[rowKey] = it }.then(
                                            if (action.testTag != null) {
                                                Modifier.testTag(action.testTag)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                    description = action.description?.localized(),
                                    trailingLoading = action.trailingLoading,
                                    held = heldRow == rowKey,
                                )
                            }
                            Spacer(Modifier.height(SheetListBottomSpacer))
                        }
                    }
                }

                ThreadMessageSheetMode.SelectText -> {
                    var selectTextMode by remember(message.id, hydratedBody) { mutableStateOf(ThreadSelectTextMode.PlainText) }
                    val selection = remember(message.id, hydratedBody, selectTextMode) { RaftNativeTextSelection() }
                    val press = remember(message.id, hydratedBody, selectTextMode) { ThreadSelectTextPressSelection() }
                    val shownText = remember(hydratedBody, selectTextMode) { threadSelectTextSheetText(hydratedBody, selectTextMode) }
                    val liveSelectedText = selection.selectedTextState
                    val hasSelection = liveSelectedText.isNotBlank()
                    SideEffect { selectTextHasSelection = liveSelectedText.isNotEmpty() }
                    DisposableEffect(Unit) { onDispose { selectTextHasSelection = false } }
                    val colors = RaftTheme.colors
                    val typography = RaftTheme.typography
                    val canQuote = insertQuoteIntoComposer != null || quoteIntoComposer != null

                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .testTag(ThreadMessageActionSheetSelectTextTag),
                    ) {
                        ThreadMessageSheetSubHeader(
                            title = stringResource(Res.string.thread_action_select_text),
                            onBack = returnToActions,
                            onClose = onDismiss,
                        )
                        RaftText(
                            text =
                                if (hasSelection) {
                                    stringResource(Res.string.thread_select_text_selected_chars, liveSelectedText.length)
                                } else {
                                    stringResource(Res.string.thread_select_text_hint)
                                },
                            style = typography.footnote,
                            color = colors.foregroundMuted,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        // #proj-mobile:#731: no scroll here. The text view below scrolls itself in the
                        // room left under the header row, so a selection handle dragged to its edge
                        // autoscrolls the text (the platform's own) instead of an outer scroll taking
                        // the drag and moving the page; the drawer still drags from its head.
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            val formattedTime =
                                currentRaftDateTimeContext(null)?.let { ctx ->
                                    formatThreadCompactTimestampLabel(message.timestampLabel, ctx)
                                } ?: ""
                            val byline =
                                listOf(authorDisplayName, formattedTime)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                            ThreadSelectTextHeaderRow(
                                byline = byline,
                                bylineColor = colors.foregroundMuted,
                                mode = selectTextMode,
                                onModeChange = { selectTextMode = it },
                            )
                            key(selectTextMode) {
                                RaftNativeSelectableText(
                                    text = shownText,
                                    style = messageBodyTextStyle.copy(color = colors.foreground),
                                    modifier =
                                        Modifier
                                            .weight(1f, fill = false)
                                            .fillMaxWidth()
                                            .padding(top = 8.dp)
                                            .testTag("thread_message_selection_text"),
                                    selection = selection,
                                    scrollsItself = true,
                                )
                            }
                        }
                        RaftMenuSeparator(Modifier.padding(horizontal = 12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RaftButton(
                                text =
                                    stringResource(
                                        if (hasSelection) {
                                            Res.string.thread_text_selection_copy_selection
                                        } else {
                                            Res.string.common_copy
                                        }
                                    ),
                                onClick = {
                                    val picked = press.take(selection::selectedText)
                                    onCopyCustomText(threadSelectTextSheetSource(picked, hydratedBody, selectTextMode))
                                    haptics.result(true)
                                },
                                modifier = Modifier.weight(1f).sheetSelectTextPressSnapshot(press, selection),
                                variant = if (hasSelection) RaftButtonVariant.Primary else RaftButtonVariant.Default,
                                size = RaftButtonSize.Lg,
                                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Copy) },
                            )
                            if (canQuote) {
                                RaftButton(
                                    text =
                                        stringResource(
                                            if (hasSelection) {
                                                Res.string.thread_select_text_quote_selection
                                            } else {
                                                Res.string.thread_action_quote
                                            }
                                        ),
                                    onClick = {
                                        val picked = press.take(selection::selectedText)
                                        onQuoteChosen()
                                        onDismiss()
                                        if (insertQuoteIntoComposer != null) {
                                            insertQuoteIntoComposer(
                                                threadSelectionQuoteInsert(
                                                    selectedText = picked,
                                                    markdown = hydratedBody,
                                                    message = message,
                                                    authorName = authorDisplayName,
                                                )
                                            )
                                        } else {
                                            val quoteMd =
                                                threadSelectTextSheetQuote(
                                                    selectedText = picked,
                                                    markdown = hydratedBody,
                                                    quoteMessageId = message.id.takeIf { !message.hasLocalSendState() },
                                                )
                                            quoteIntoComposer?.invoke(quoteMd)
                                        }
                                    },
                                    modifier = Modifier.weight(1f).sheetSelectTextPressSnapshot(press, selection),
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Lg,
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.TextQuote) },
                                )
                            }
                        }
                    }
                }

                ThreadMessageSheetMode.EmojiPicker -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .testTag(ThreadMessageActionSheetEmojiPickerTag),
                    ) {
                        ThreadMessageSheetSubHeader(
                            title = stringResource(Res.string.thread_action_add_reaction),
                            onBack = returnToActions,
                            onClose = onDismiss,
                        )
                        RaftEmojiPickerPanel(
                            preferences = emojiPickerPreferences,
                            catalog = RaftEmojiCatalog.Default,
                            onSelect = { emoji ->
                                onReact(emoji)
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            gridHeight = null,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Whether a drag may close the message sheet: not on Select Text while text is selected there
 * ([RaftDrawer]'s `dismissByDragEnabled`), so a drag meant for the text never discards the selection.
 */
internal fun threadMessageSheetDismissByDrag(mode: ThreadMessageSheetMode, hasSelection: Boolean): Boolean =
    !(mode == ThreadMessageSheetMode.SelectText && hasSelection)

@Composable
private fun ThreadMessageSheetSubHeader(
    title: String,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftDrawerDragArea()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RaftBackButton(
            onClick = onBack,
            label = stringResource(Res.string.common_back),
        )
        RaftText(
            text = title,
            style = RaftTheme.typography.headline,
            color = RaftTheme.colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        RaftCloseButton(
            onClick = onClose,
            label = stringResource(Res.string.common_close),
        )
    }
}

@Composable
private fun ThreadMessageSheetInlineDeleteConfirm(
    onCancel: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    val colors = RaftTheme.colors
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = SheetListHorizontalPadding + 4.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(RaftRadius.Control))
                .background(colors.dangerSoft)
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RaftText(
            text = stringResource(Res.string.thread_message_delete_confirm_prompt),
            style = RaftTheme.typography.callout,
            color = colors.dangerStrong,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
            )
            RaftButton(
                text = stringResource(Res.string.common_delete),
                onClick = onConfirmDelete,
                modifier = Modifier.weight(1f),
                variant = RaftButtonVariant.Danger,
                size = RaftButtonSize.Md,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Trash2) },
            )
        }
    }
}

/**
 * The actions as laid out (web `measureActions`): the actions column, the scrolled list in it and
 * each row, read after layout to fit Compact to them.
 */
private class ThreadMessageSheetFitProbe {
    var outer: LayoutCoordinates? = null
    var list: LayoutCoordinates? = null
    var scroll: ScrollState? = null
    val rows = HashMap<String, LayoutCoordinates>()

    /**
     * Where the actions end below the sheet's top and each row's middle (both plus the bottom safe
     * area, so a cut sits above the home indicator), or null before they are laid out. The list
     * is measured at its full height, however much of it the sheet shows.
     */
    fun measure(chrome: RaftDrawerChrome): Pair<Float, List<Float>>? {
        val outer = outer?.takeIf { it.isAttached } ?: return null
        val list = list?.takeIf { it.isAttached } ?: return null
        // The list's content is placed scrolled up by the scroll offset: undo it.
        val listTop = outer.localPositionOf(list, Offset.Zero).y + (scroll?.value ?: 0)
        val base = chrome.topPx + listTop
        val contentPx = base + list.size.height + chrome.bottomPx
        val mids =
            rows.values
                .filter { it.isAttached }
                .map { row -> base + list.localPositionOf(row, Offset.Zero).y + row.size.height / 2f + chrome.bottomPx }
                .sorted()
        return contentPx to mids
    }
}
