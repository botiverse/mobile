package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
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
import build.raft.designsystem.components.RaftBackButton
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.RaftDrawer
import build.raft.designsystem.components.RaftDrawerDetent
import build.raft.designsystem.components.RaftDrawerState
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.raftDrawerDragArea
import build.raft.designsystem.components.raftDrawerNestedScroll
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftMenuMetrics
import build.raft.designsystem.tokens.RaftRadius
import kotlinx.coroutines.launch

/*
 * #proj-mobile:#425 / #proj-mobile:#462 / #28: the touch message action sheet, web
 * MessageActionSheet (botiverse/slock #17495) on the design system's [RaftDrawer]:
 *
 * - Three detents as the web's raft-ui Drawer `snapPoints` (messageActionSheetModel.ts): 48% of
 *   the window ([ThreadMessageSheetDetent.Compact], where it opens), 72%
 *   ([ThreadMessageSheetDetent.Expanded]) and 82% ([ThreadMessageSheetDetent.Full], the drawer's
 *   own height). The grab handle, the quick reactions row and a sub-page's head drag it; the
 *   actions list hands a drag to it ([raftDrawerNestedScroll]); it settles, closes and moves as
 *   every [RaftDrawer] (240ms `ease-slide`, no haptics on a detent change).
 * - Morphs in place between [ThreadMessageSheetMode.Actions], [ThreadMessageSheetMode.SelectText]
 *   (native TextView/UITextView handles with reactive selection buttons) and
 *   [ThreadMessageSheetMode.EmojiPicker] without stacking a second sheet. As on the web, a sub-page
 *   keeps the sheet at its full height (its only detent, so its Copy / Quote footer never slips
 *   under the window's edge), and going back returns to the detent the actions were at. System
 *   Back steps back from a sub-page (and out of the inline delete confirmation) before it closes.
 * - Action rows show their press on touch-down (no 100ms scroll delay), tick a light haptic and
 *   run on release with no delay.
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

/** The sheet's heights: the web's `MESSAGE_ACTION_SHEET_*_SNAP` (fractions of the window, the top one the drawer's 82%). */
internal enum class ThreadMessageSheetDetent(val detent: RaftDrawerDetent) {
    Compact(RaftDrawerDetent.Fraction(0.48f)),
    Expanded(RaftDrawerDetent.Fraction(0.72f)),
    Full(RaftDrawerDetent.Default),
}

/** The actions' detents (web `MESSAGE_ACTION_SHEET_SNAP_POINTS`). */
internal val ThreadMessageSheetActionsDetents: List<RaftDrawerDetent> = ThreadMessageSheetDetent.entries.map { it.detent }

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
 * - Uses zero row scaling and zero post-tap delay so taps react instantaneously on release.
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
) {
    val colors = RaftTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val clickablePressed by interactionSource.collectIsPressedAsState()
    var touchPressed by remember { mutableStateOf(false) }
    LaunchedEffect(pressTrackingEnabled) {
        if (!pressTrackingEnabled) touchPressed = false
    }
    val visuallyPressed = enabled && touchPressed
    val itemRadius = RaftMenuMetrics.ItemRadius
    RaftMenuItem(
        text = text,
        onClick = { if (enabled) onClick() },
        modifier =
            modifier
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
) {
    val reactionAtlasImage = LocalThreadReactionAtlasImage.current
    val selectionHost = LocalThreadInPlaceTextSelectionHost.current
    val quoteIntoComposer = selectionHost?.quoteIntoComposer
    val insertQuoteIntoComposer = selectionHost?.insertQuoteIntoComposer
    val authorDisplayName = message.localizedAuthorName()
    val menuPendingQuote =
        if (insertQuoteIntoComposer != null || quoteIntoComposer != null) {
            threadMessageMenuPendingQuote(message, authorDisplayName)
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
    // The detent the actions were at, to go back to from a sub-page (web `actionsSnapPoint`).
    var actionsDetent by remember(message.id) { mutableStateOf(initialDetent.detent) }
    // Back, a scrim tap and a drag down slide the sheet away first; it is gone ([onDismiss]) after.
    var visible by remember(message.id) { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    var mode by remember(message.id) { mutableStateOf(initialMode) }
    var confirmDeleteLocal by remember(message.id) { mutableStateOf(false) }
    var dismissActionDispatched by remember(message.id) { mutableStateOf(false) }

    val currentOnSelectTextOpened by rememberUpdatedState(onSelectTextOpened)
    val currentOnEmojiPickerOpened by rememberUpdatedState(onEmojiPickerOpened)

    // A sub-page keeps the sheet at its full height, its one detent (web `MESSAGE_ACTION_SHEET_SUBVIEW_SNAP_POINTS`).
    val openSubPage: (ThreadMessageSheetMode) -> Unit =
        remember(message.id, sheetState, scope) {
            { subPage ->
                if (mode == ThreadMessageSheetMode.Actions) actionsDetent = sheetState.detent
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
                sheetState.updateDetents(ThreadMessageSheetActionsDetents)
                scope.launch { sheetState.animateTo(actionsDetent) }
            }
        }

    val actions =
        remember(
            message,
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
                            threadMessageMenuQuote(message)?.let { quoteIntoComposer?.invoke(it) }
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
        val haptic = LocalHapticFeedback.current
        fun performTapHaptic() {
            runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }

        fun triggerSheetAction(
            dismissOnSelect: Boolean,
            staysInSheet: Boolean,
            action: () -> Unit,
        ) {
            if (dismissActionDispatched) return
            val marksDismiss = dismissOnSelect && !staysInSheet
            if (marksDismiss) {
                dismissActionDispatched = true
            }
            performTapHaptic()
            try {
                action()
            } catch (t: Throwable) {
                if (marksDismiss) {
                    dismissActionDispatched = false
                }
                throw t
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
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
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
                                                    performTapHaptic()
                                                    openEmojiPicker()
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                )
                            }
                            RaftMenuSeparator(Modifier.padding(horizontal = 12.dp))
                        }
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
                            RaftMenuSeparator(Modifier.padding(horizontal = 12.dp))
                        }
                        val scrollState = rememberScrollState()
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .raftDrawerNestedScroll()
                                    .verticalScroll(scrollState)
                                    .padding(horizontal = 8.dp, vertical = SheetListVerticalPadding),
                        ) {
                            if (link != null) {
                                ThreadMessageLinkMenuUrl(link.url)
                                link.items.forEach { item ->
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
                                            )
                                        },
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
                                        )
                                    },
                                    modifier =
                                        if (action.testTag != null) {
                                            Modifier.testTag(action.testTag)
                                        } else {
                                            Modifier
                                        },
                                    description = action.description?.localized(),
                                    trailingLoading = action.trailingLoading,
                                )
                            }
                            Spacer(Modifier.height(SheetListBottomSpacer))
                        }
                    }
                }

                ThreadMessageSheetMode.SelectText -> {
                    val selection = remember(message.id) { RaftNativeTextSelection() }
                    val press = remember(message.id) { ThreadSelectTextPressSelection() }
                    val shownText = remember(message.body) { threadSelectTextSheetText(message.body) }
                    val liveSelectedText = selection.selectedTextState
                    val hasSelection = liveSelectedText.isNotBlank()
                    val colors = RaftTheme.colors
                    val typography = RaftTheme.typography
                    val scrollState = rememberScrollState()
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
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .raftDrawerNestedScroll()
                                    .verticalScroll(scrollState)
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
                            if (byline.isNotEmpty()) {
                                RaftText(byline, style = typography.footnote, color = colors.foregroundMuted)
                            }
                            RaftNativeSelectableText(
                                text = shownText,
                                style = messageBodyTextStyle.copy(color = colors.foreground),
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("thread_message_selection_text"),
                                selection = selection,
                            )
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
                                    performTapHaptic()
                                    val picked = press.take(selection::selectedText)
                                    onCopyCustomText(threadSelectTextSheetSource(picked, message.body))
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
                                        performTapHaptic()
                                        val picked = press.take(selection::selectedText)
                                        onQuoteChosen()
                                        onDismiss()
                                        if (insertQuoteIntoComposer != null) {
                                            insertQuoteIntoComposer(
                                                threadSelectionQuoteInsert(
                                                    selectedText = picked,
                                                    markdown = message.body,
                                                    message = message,
                                                    authorName = authorDisplayName,
                                                )
                                            )
                                        } else {
                                            val quoteMd =
                                                threadSelectTextSheetQuote(
                                                    selectedText = picked,
                                                    markdown = message.body,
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
                                performTapHaptic()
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
                .padding(horizontal = 12.dp, vertical = 8.dp)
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
