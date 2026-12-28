package build.raft.app

import build.raft.app.components.enabled
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode
import build.raft.app.components.silent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.designsystem.components.RaftPullToRefresh
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftActivityAction
import build.raft.app.data.RaftActivityActionSurface
import build.raft.app.data.RaftDraftChannelPlace
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ToAnswerAddressee
import build.raft.app.data.ToAnswerCardKind
import build.raft.app.data.ToAnswerConversation
import build.raft.app.data.ToAnswerEnded
import build.raft.app.data.ToAnswerItem
import build.raft.app.data.ToAnswerOpened
import build.raft.app.data.ToAnswerRequesterType
import build.raft.app.data.ToAnswerStatus
import build.raft.app.data.parseRaftDraftChannelPlace
import build.raft.app.data.renderActionCardMsgText
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MillisPerDay
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.*
import build.raft.app.thread.QUESTION_SUBMIT_UNDO_MS
import build.raft.app.thread.RaftMessageLink
import build.raft.app.thread.buildRaftMessageLink
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftConversationKindGlyph
import build.raft.designsystem.components.RaftConversationKindIcon
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftInboxItemLeading
import build.raft.designsystem.components.raftPointerHover
import build.raft.designsystem.components.raftPointerHoverPosition
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftStateOverlay
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.components.rememberRaftInteractionSource
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Activity's "To answer" list (botiverse/slock #17252 / #17261, #triage:#654 phase 2 placement A,
 * `features/thread/ToAnswerList.tsx`, behind `to_answer_list`): open question, confirm, and
 * request cards waiting on the signed-in reader, grouped by day, with live ended-row fade and
 * tap-to-open navigation at the card's message.
 */

internal val ActivityToAnswerFilterIcon: RaftLucideIconName = RaftLucideIconName.CircleQuestionMark

private val ToAnswerLeadingAvatar: Dp = 35.dp

internal const val TO_ANSWER_MENU_ACTION_OPEN = "open"
internal const val TO_ANSWER_MENU_ACTION_COPY_LINK = "copy-link"
internal const val TO_ANSWER_MENU_ACTION_CLOSE_CARD = "close-card"
internal const val TO_ANSWER_CLOSING_ROW_TAG = "to-answer-closing"
internal const val TO_ANSWER_CLOSING_UNDO_TAG = "to-answer-closing-undo"

/**
 * Thread-safe Compose snapshot state for "To answer" cards whose close request is in flight or
 * waiting for `SharedToAnswerStore` state collection to deliver `ended`.
 *
 * Updates [ids] synchronously when the Undo wait commits (eliminating the 1-frame `StateFlow`
 * collection lag between leaving `waitingIds` and entering `closingMessageIds`), holds the id
 * across `endRow` until the observed [SharedToAnswerState] reflects `ended` (or removes the row),
 * and drops the id immediately on failure or cancellation so the open card returns cleanly.
 */
@Stable
internal class ToAnswerClosingState {
    private val lock = SynchronizedObject()
    private val active = LinkedHashSet<String>()
    var ids by mutableStateOf<Set<String>>(emptySet())
        private set

    fun tryStart(messageId: String): Boolean =
        synchronized(lock) {
            if (!active.add(messageId)) return@synchronized false
            ids = active.toSet()
            true
        }

    fun remove(messageId: String) {
        synchronized(lock) {
            if (active.remove(messageId)) {
                ids = active.toSet()
            }
        }
    }

    fun reconcile(state: SharedToAnswerState) {
        synchronized(lock) {
            if (active.isEmpty()) return@synchronized
            val listedIds = state.items.mapTo(HashSet(), ToAnswerItem::messageId)
            if (active.removeAll { id -> id in state.ended || id !in listedIds }) {
                ids = active.toSet()
            }
        }
    }
}

/** UI wiring passed into [SharedActivityPanelContent] for Activity's "To answer" filter choice. */
@Immutable
internal data class ActivityToAnswerUiState(
    val enabled: Boolean = false,
    val selected: Boolean = false,
    val state: SharedToAnswerState = SharedToAnswerState(),
    val pullRefreshing: Boolean = false,
    val closingMessageIds: Set<String> = emptySet(),
    val onSelect: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onPullRefresh: () -> Unit = {},
    val onSilentRefresh: () -> Unit = {},
    val onOpenItem: (ToAnswerItem) -> Unit = {},
    val onCopyLink: ((ToAnswerItem) -> Unit)? = null,
    val onCloseCard: ((ToAnswerItem) -> Unit)? = null,
) {
    val showing: Boolean get() = enabled && selected
    val count: Int get() = if (enabled) state.count else 0

    companion object {
        val Disabled = ActivityToAnswerUiState()
    }
}

/**
 * Whether the viewer may close the card from its "To answer" row menu (web `canCloseToAnswerItem`,
 * botiverse/slock #17668): every listed card is open and answerable by the reader, and only
 * `question:ask` cards (`Question` and `Confirm`) support answerer close — never `Request` cards.
 * The server checks permission again on `POST /api/actions/:messageId/close`.
 */
internal fun canCloseToAnswerItem(item: ToAnswerItem): Boolean =
    item.kind == ToAnswerCardKind.Question || item.kind == ToAnswerCardKind.Confirm

/**
 * Builds the card's message permalink, matching web `toAnswerMessageLink` (botiverse/slock #17668)
 * and a message's Copy link: a thread reply links to its parent channel/DM with the thread open,
 * and a channel, DM, or task conversation links directly to that conversation at `messageId`.
 */
internal fun toAnswerMessagePermalink(
    serverSlug: String?,
    item: ToAnswerItem,
    webBaseUrl: String? = null,
): String? {
    val cleanSlug = serverSlug?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val conv = item.conversation
    val parent = conv.parent
    val parentMessageId = conv.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }
    val link =
        if (conv.type.equals("thread", ignoreCase = true) && parent != null && parentMessageId != null) {
            RaftMessageLink(
                serverSlug = cleanSlug,
                routeKind = if (parent.type.equals("dm", ignoreCase = true)) ConversationKind.DirectMessage else ConversationKind.Channel,
                channelId = parent.id,
                messageId = item.messageId,
                threadParentMessageId = parentMessageId,
            )
        } else {
            RaftMessageLink(
                serverSlug = cleanSlug,
                routeKind = if (conv.type.equals("dm", ignoreCase = true)) ConversationKind.DirectMessage else ConversationKind.Channel,
                channelId = conv.id,
                messageId = item.messageId,
            )
        }
    return buildRaftMessageLink(link, webUrl = webBaseUrl)
}

/** Ordered action ids offered by a "To answer" row's long-press / right-click menu (`slock#17668`). */
internal fun toAnswerRowMenuActionIds(
    item: ToAnswerItem,
    ended: ToAnswerEnded?,
    closeWaiting: Boolean,
    closing: Boolean,
    hasCopyLink: Boolean,
    hasCloseCard: Boolean,
): List<String> =
    buildList {
        add(TO_ANSWER_MENU_ACTION_OPEN)
        if (hasCopyLink) add(TO_ANSWER_MENU_ACTION_COPY_LINK)
        if (hasCloseCard && canCloseToAnswerItem(item) && ended == null && !closeWaiting && !closing) {
            add(TO_ANSWER_MENU_ACTION_CLOSE_CARD)
        }
    }

internal fun toAnswerRowMenuItems(
    actionIds: List<String>,
    labelForAction: (String) -> String,
): List<RaftBaseMenuItem> =
    actionIds.map { actionId ->
        RaftBaseMenuItem(
            id = actionId,
            label = labelForAction(actionId),
            icon =
                when (actionId) {
                    TO_ANSWER_MENU_ACTION_OPEN -> RaftLucideIconName.MessageSquare
                    TO_ANSWER_MENU_ACTION_COPY_LINK -> RaftLucideIconName.Link
                    TO_ANSWER_MENU_ACTION_CLOSE_CARD -> RaftLucideIconName.X
                    else -> null
                },
            dividerBefore = actionId == TO_ANSWER_MENU_ACTION_CLOSE_CARD,
        )
    }

@Composable
private fun toAnswerRowActionLabel(actionId: String): String =
    when (actionId) {
        TO_ANSWER_MENU_ACTION_OPEN -> stringResource(Res.string.activity_to_answer_menu_open)
        TO_ANSWER_MENU_ACTION_COPY_LINK -> stringResource(Res.string.thread_action_copy_link)
        TO_ANSWER_MENU_ACTION_CLOSE_CARD -> stringResource(Res.string.activity_to_answer_menu_close_card)
        else -> ""
    }

/**
 * Holds pending Undo waits for "Close card" actions started from "To answer" row menus
 * (web `useToAnswerRowClose`, botiverse/slock #17668): waits [delayMillis] (`QUESTION_SUBMIT_UNDO_MS`)
 * before invoking [onCommit], cancels cleanly on Undo or remote end, and flushes immediately on
 * lifecycle stop or list disposal.
 */
private class ToAnswerPendingCloseController(
    private val scope: CoroutineScope,
    private val isEnded: (String) -> Boolean,
    private val onCommit: (ToAnswerItem) -> Unit,
    private val delayMillis: Long = QUESTION_SUBMIT_UNDO_MS,
) {
    private val pending = mutableMapOf<String, Pair<ToAnswerItem, Job>>()
    var waitingIds by mutableStateOf<Set<String>>(emptySet())
        private set

    fun start(item: ToAnswerItem) {
        val id = item.messageId
        if (id in pending || isEnded(id)) return
        val job =
            scope.launch {
                delay(delayMillis)
                commit(id)
            }
        pending[id] = item to job
        waitingIds = pending.keys.toSet()
    }

    fun undo(messageId: String) {
        val entry = pending.remove(messageId) ?: return
        entry.second.cancel()
        waitingIds = pending.keys.toSet()
    }

    fun cancelEnded(endedIds: Set<String>) {
        if (pending.isEmpty()) return
        var changed = false
        for (id in endedIds) {
            val entry = pending.remove(id) ?: continue
            entry.second.cancel()
            changed = true
        }
        if (changed) waitingIds = pending.keys.toSet()
    }

    fun flushAll() {
        if (pending.isEmpty()) return
        val entries = pending.entries.toList()
        pending.clear()
        waitingIds = emptySet()
        for ((id, pair) in entries) {
            pair.second.cancel()
            if (!isEnded(id)) {
                onCommit(pair.first)
            }
        }
    }

    private fun commit(messageId: String) {
        val entry = pending.remove(messageId) ?: return
        waitingIds = pending.keys.toSet()
        if (!isEnded(messageId)) {
            onCommit(entry.first)
        }
    }
}

internal enum class ToAnswerPluralCategory { One, Few, Many, Other }

/** CLDR cardinal plural category for the 8 supported app locales (Russian uses one/few/many; others one/other). */
internal fun toAnswerPluralCategory(count: Int, displayLocale: String): ToAnswerPluralCategory {
    val absCount = kotlin.math.abs(count)
    if (displayLocale.equals("ru", ignoreCase = true) || displayLocale.startsWith("ru-", ignoreCase = true)) {
        val mod10 = absCount % 10
        val mod100 = absCount % 100
        return when {
            mod10 == 1 && mod100 != 11 -> ToAnswerPluralCategory.One
            mod10 in 2..4 && mod100 !in 12..14 -> ToAnswerPluralCategory.Few
            else -> ToAnswerPluralCategory.Many
        }
    }
    return if (absCount == 1) ToAnswerPluralCategory.One else ToAnswerPluralCategory.Other
}

/** Whole days left until [expiresAt], rounded up (`Math.ceil(left / 86_400_000)`); null without one or once past. */
internal fun toAnswerDaysLeft(expiresAt: String?, nowEpochMillis: Long): Int? {
    val raw = expiresAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val at = parseRaftTimestampEpochMillisOrNull(raw) ?: return null
    val left = at - nowEpochMillis
    if (left <= 0L) return null
    return ((left + MillisPerDay - 1L) / MillisPerDay).toInt()
}

private val ToAnswerKnownTopLevelTypes = setOf("channel", "private", "joint", "dm", "public", "group")

private fun toAnswerConversationKindOrNull(wireType: String): ConversationKind? =
    when (wireType.trim().lowercase()) {
        "dm" -> ConversationKind.DirectMessage
        "thread" -> ConversationKind.Thread
        "task" -> ConversationKind.Task
        "joint" -> ConversationKind.Joint
        "channel", "private", "public", "group" -> ConversationKind.Channel
        else -> parseConversationKindOrNull(wireType)
    }

/**
 * Adaptive detail selection `threadId` matching [WireThreadLaunchPayload.toRaftAdaptiveDetailIdentity]
 * for a resolved [HomeMessageOpenRequest], used to highlight the open "To answer" row while its
 * conversation remains in Activity's right detail pane (botiverse/slock #18023).
 */
internal fun HomeMessageOpenRequest.adaptiveDetailThreadId(): String? =
    conversationIdentity.threadStreamChannelId()?.trim()?.takeIf { it.isNotEmpty() }
        ?: conversationIdentity.threadParentMessageId()?.trim()?.takeIf { it.isNotEmpty() }
        ?: conversationIdentity.threadId.value.trim().takeIf { it.isNotEmpty() }

/**
 * Resolves which "To answer" row should render as active/selected in Activity's list (web
 * `openedMessageId`, botiverse/slock #18023):
 * - On wide split layouts ([externalSelectionOwned] == true), highlights [opened.messageId] only
 *   while its conversation [opened.threadId] is still the one open in the detail pane and no
 *   Artifact covers it, distinguishing multiple cards in the same conversation.
 * - On narrow/phone layouts ([externalSelectionOwned] == false), returns `null` because tapping
 *   pushes a standalone conversation page rather than showing a side-by-side detail pane.
 */
internal fun toAnswerSelectedMessageId(
    items: List<ToAnswerItem>,
    opened: ToAnswerOpened?,
    externalSelectedThreadId: String?,
    externalSelectedArtifactId: String? = null,
    externalSelectionOwned: Boolean = false,
): String? {
    if (!externalSelectionOwned) return null
    if (!externalSelectedArtifactId.isNullOrBlank()) return null
    val selectedThreadId = externalSelectedThreadId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val currentOpened = opened ?: return null
    if (currentOpened.threadId != selectedThreadId) return null
    return currentOpened.messageId.takeIf { id -> items.any { it.messageId == id } }
}

/**
 * Resolves a tap on a "To answer" row into a [ConversationOpenResolution] focused at
 * [ToAnswerItem.messageId] (reusing Activity's canonical conversation open resolver and task
 * conversation launch path). Returns [ConversationOpenResolution.Pending] for threads missing
 * parent context (not yet in [conversationDirectory]) or unknown conversation types so the caller
 * can fall back to `GET /channels/:id` ([resolveFromChannelPlace], web `resolveMessagePlace`).
 */
internal fun ToAnswerItem.toHomeMessageOpenRequest(
    serverId: String,
    conversationDirectory: SharedConversationDirectoryState,
    diagnosticsLogger: (String) -> Unit = {},
): ConversationOpenResolution {
    val convId = conversation.id.trim()
    if (conversation.type.equals("task", ignoreCase = true) && convId.isNotEmpty()) {
        return ConversationOpenResolution.Resolved(
            HomeMessageOpenRequest(
                conversationIdentity = taskConversationLaunchIdentity(ChannelId(convId)),
                anchorMessageId = messageId.takeIf { it.isNotBlank() },
            )
        )
    }
    val normalizedType = conversation.type.trim().lowercase()
    val isThread =
        normalizedType == "thread" ||
            (conversation.parent != null && !conversation.parentMessageId.isNullOrBlank())
    val sourceIdentity =
        if (isThread) {
            ConversationOpenSourceMessageIdentity(
                source = ConversationOpenSource.ActivityRow,
                messageId = messageId.takeIf { it.isNotBlank() },
                channelId = convId.takeIf { it.isNotEmpty() },
                threadChannelId = convId.takeIf { it.isNotEmpty() },
                parentChannelId = conversation.parent?.id?.takeIf { it.isNotBlank() },
                parentMessageId = conversation.parentMessageId?.takeIf { it.isNotBlank() },
                conversationKind = ConversationKind.Thread,
                parentConversationKind = conversation.parent?.type?.let(::toAnswerConversationKindOrNull),
            )
        } else {
            val knownKind =
                if (normalizedType in ToAnswerKnownTopLevelTypes) {
                    toAnswerConversationKindOrNull(normalizedType)
                } else {
                    null
                }
            ConversationOpenSourceMessageIdentity(
                source = ConversationOpenSource.ActivityRow,
                messageId = messageId.takeIf { it.isNotBlank() },
                channelId = convId.takeIf { it.isNotEmpty() },
                conversationKind = knownKind,
            )
        }
    return resolveOpenRequest(
        serverId = serverId,
        sourceMessageIdentity = sourceIdentity,
        conversationDirectory = conversationDirectory,
        diagnosticsLogger = diagnosticsLogger,
    )
}

/**
 * Fallback resolution for a "To answer" row after `GET /channels/:id` ([RaftDraftChannelPlace]),
 * matching web `resolveMessagePlace` (botiverse/slock #18023): resolves threads missing parent
 * context (including DM threads via [conversationDirectory]), task conversations, DMs, and channels.
 */
internal fun ToAnswerItem.resolveFromChannelPlace(
    place: RaftDraftChannelPlace?,
    serverId: String,
    conversationDirectory: SharedConversationDirectoryState,
    diagnosticsLogger: (String) -> Unit = {},
): ConversationOpenResolution {
    val anchor = messageId.takeIf { it.isNotBlank() }
    val convId = place?.id?.trim()?.takeIf { it.isNotEmpty() } ?: conversation.id.trim()
    val resolvedType = place?.type?.trim()?.lowercase()
    if (resolvedType == "task" && convId.isNotEmpty()) {
        return ConversationOpenResolution.Resolved(
            HomeMessageOpenRequest(
                conversationIdentity = taskConversationLaunchIdentity(ChannelId(convId)),
                anchorMessageId = anchor,
            )
        )
    }
    if (resolvedType == "thread") {
        val parentChannelId = place.parentChannelId?.takeIf { it.isNotBlank() } ?: conversation.parent?.id?.takeIf { it.isNotBlank() }
        val parentMessageId = place.parentMessageId?.takeIf { it.isNotBlank() } ?: conversation.parentMessageId?.takeIf { it.isNotBlank() }
        val parentKind =
            conversation.parent?.type?.let(::toAnswerConversationKindOrNull)
                ?: parentChannelId?.let(conversationDirectory::resolve)
                    ?.takeUnless { it.surfaceKind == RaftThreadSurfaceKind.ReplyThread }
                    ?.let { projection ->
                        parseConversationKindOrNull(projection.channelKind)
                            ?: parseConversationKindOrNull(projection.surfaceKind)
                    }
        return resolveOpenRequest(
            serverId = serverId,
            sourceMessageIdentity =
                ConversationOpenSourceMessageIdentity(
                    source = ConversationOpenSource.ActivityRow,
                    messageId = anchor,
                    channelId = convId.takeIf { it.isNotEmpty() },
                    threadChannelId = convId.takeIf { it.isNotEmpty() },
                    parentChannelId = parentChannelId,
                    parentMessageId = parentMessageId,
                    conversationKind = ConversationKind.Thread,
                    parentConversationKind = parentKind,
                    jointChannelId = place.jointChannelId,
                ),
            conversationDirectory = conversationDirectory,
            diagnosticsLogger = diagnosticsLogger,
        )
    }
    if (place != null && resolvedType != null && resolvedType in ToAnswerKnownTopLevelTypes) {
        return resolveOpenRequest(
            serverId = serverId,
            sourceMessageIdentity =
                ConversationOpenSourceMessageIdentity(
                    source = ConversationOpenSource.ActivityRow,
                    messageId = anchor,
                    channelId = convId.takeIf { it.isNotEmpty() },
                    conversationKind = toAnswerConversationKindOrNull(resolvedType),
                    jointChannelId = place.jointChannelId,
                ),
            conversationDirectory = conversationDirectory,
            diagnosticsLogger = diagnosticsLogger,
        )
    }
    // Lookup failed or returned an unresolvable sub-conversation: never misroute a thread onto a
    // bare channel surface; fall back to Channel only for unknown non-thread rows with a channel id.
    val isThreadRow =
        conversation.type.equals("thread", ignoreCase = true) ||
            resolvedType == "thread" ||
            (conversation.parent != null && !conversation.parentMessageId.isNullOrBlank())
    if (!isThreadRow && convId.isNotEmpty()) {
        return resolveOpenRequest(
            serverId = serverId,
            sourceMessageIdentity =
                ConversationOpenSourceMessageIdentity(
                    source = ConversationOpenSource.ActivityRow,
                    messageId = anchor,
                    channelId = convId,
                    conversationKind = ConversationKind.Channel,
                ),
            conversationDirectory = conversationDirectory,
            diagnosticsLogger = diagnosticsLogger,
        )
    }
    return ConversationOpenResolution.Pending(
        sourceMessageIdentity =
            ConversationOpenSourceMessageIdentity(
                source = ConversationOpenSource.ActivityRow,
                messageId = anchor,
                channelId = convId.takeIf { it.isNotEmpty() },
                threadChannelId = convId.takeIf { it.isNotEmpty() && isThreadRow },
                parentChannelId = conversation.parent?.id?.takeIf { it.isNotBlank() },
                parentMessageId = conversation.parentMessageId?.takeIf { it.isNotBlank() },
                conversationKind = if (isThreadRow) ConversationKind.Thread else null,
            ),
        reason = if (place == null) "to_answer_place_lookup_failed" else "thread_parent_unresolved",
    )
}

/** Foreground `GET /channels/:id` lookup used by [ToAnswerOpenCoordinator] when a row lacks parent/type context. */
internal suspend fun RaftNetworkClient.fetchToAnswerChannelPlace(
    serverId: String,
    channelId: String,
): RaftDraftChannelPlace? {
    val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
    val cleanChannelId = channelId.trim().takeIf { it.isNotEmpty() } ?: return null
    val response =
        try {
            request(
                priority = DataRequestPriority.Foreground,
                path = "channels/$cleanChannelId",
                serverIdOverride = ServerId(cleanServerId),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            return null
        }
    return if (response.isSuccessful) parseRaftDraftChannelPlace(response.bodyText) else null
}

/**
 * Coordinates opening a "To answer" row (botiverse/slock #18023): resolves synchronously when the
 * row carries enough context (channel, DM, task, thread with parent, or directory-cached thread),
 * otherwise falls back to `GET /channels/:id` (`resolveMessagePlace`) while fencing against a newer
 * press, a server switch, a detail-pane selection change, or disposal so a late answer never opens
 * over something else.
 */
internal class ToAnswerOpenCoordinator(
    private val scope: CoroutineScope,
    private val currentServerId: () -> String,
    private val currentConversationDirectory: () -> SharedConversationDirectoryState,
    private val currentDetailSelection: () -> Pair<String?, String?>,
    private val loadChannelPlace: suspend (serverId: String, channelId: String) -> RaftDraftChannelPlace?,
    private val onResolved: (item: ToAnswerItem, serverId: String, request: HomeMessageOpenRequest) -> Unit,
    private val onPending: (item: ToAnswerItem, reason: String) -> Unit,
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    private var generation: Long = 0L
    private var activeLookupJob: Job? = null

    fun cancelPending() {
        generation += 1L
        activeLookupJob?.cancel()
        activeLookupJob = null
    }

    fun open(item: ToAnswerItem) {
        val requestGen = ++generation
        activeLookupJob?.cancel()
        activeLookupJob = null
        val serverIdAtPress = currentServerId().trim()
        val directoryAtPress = currentConversationDirectory()
        when (
            val resolution =
                item.toHomeMessageOpenRequest(
                    serverId = serverIdAtPress,
                    conversationDirectory = directoryAtPress,
                    diagnosticsLogger = diagnosticsLogger,
                )
        ) {
            is ConversationOpenResolution.Resolved -> {
                onResolved(item, serverIdAtPress, resolution.request)
            }
            is ConversationOpenResolution.Pending -> {
                val convId = item.conversation.id.trim()
                if (convId.isEmpty() || serverIdAtPress.isEmpty()) {
                    onPending(item, resolution.reason)
                    return
                }
                val selectionAtPress = currentDetailSelection()
                activeLookupJob =
                    scope.launch {
                        val place =
                            try {
                                loadChannelPlace(serverIdAtPress, convId)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Throwable) {
                                null
                            }
                        if (requestGen != generation) return@launch
                        if (currentServerId().trim() != serverIdAtPress) return@launch
                        if (currentDetailSelection() != selectionAtPress) return@launch
                        activeLookupJob = null
                        when (
                            val fallback =
                                item.resolveFromChannelPlace(
                                    place = place,
                                    serverId = serverIdAtPress,
                                    conversationDirectory = currentConversationDirectory(),
                                    diagnosticsLogger = diagnosticsLogger,
                                )
                        ) {
                            is ConversationOpenResolution.Resolved ->
                                onResolved(item, serverIdAtPress, fallback.request)
                            is ConversationOpenResolution.Pending ->
                                onPending(item, fallback.reason)
                        }
                    }
            }
        }
    }
}

@Composable
internal fun toAnswerHeaderSubtitle(count: Int): String {
    val locale = rememberActionCardDisplayLocale()
    val res =
        when (toAnswerPluralCategory(count, locale)) {
            ToAnswerPluralCategory.One -> Res.string.activity_to_answer_subtitle_one
            ToAnswerPluralCategory.Few -> Res.string.activity_to_answer_subtitle_few
            ToAnswerPluralCategory.Many -> Res.string.activity_to_answer_subtitle_many
            ToAnswerPluralCategory.Other -> Res.string.activity_to_answer_subtitle_other
        }
    return stringResource(res, count)
}

@Composable
private fun toAnswerExpiresInText(days: Int, displayLocale: String): String {
    val res =
        when (toAnswerPluralCategory(days, displayLocale)) {
            ToAnswerPluralCategory.One -> Res.string.activity_to_answer_expires_in_one
            ToAnswerPluralCategory.Few -> Res.string.activity_to_answer_expires_in_few
            ToAnswerPluralCategory.Many -> Res.string.activity_to_answer_expires_in_many
            ToAnswerPluralCategory.Other -> Res.string.activity_to_answer_expires_in_other
        }
    return stringResource(res, days)
}

@Composable
private fun toAnswerEndedLine(ended: ToAnswerEnded): String {
    val byName = ended.byName?.trim()?.takeIf { it.isNotEmpty() }
    return when (ended.state) {
        "executed" ->
            if (byName != null) {
                stringResource(Res.string.activity_to_answer_ended_answered_by, byName)
            } else {
                stringResource(Res.string.activity_to_answer_ended_answered)
            }
        "withdrawn" -> stringResource(Res.string.activity_to_answer_ended_withdrawn)
        "expired" -> stringResource(Res.string.activity_to_answer_ended_expired)
        "closed" ->
            if (byName != null) {
                stringResource(Res.string.activity_to_answer_ended_closed_by, byName)
            } else {
                stringResource(Res.string.activity_to_answer_ended_closed)
            }
        else -> stringResource(Res.string.activity_to_answer_ended_other)
    }
}

@Composable
private fun toAnswerWhereLabel(conversation: ToAnswerConversation): String {
    val dmLabel = stringResource(Res.string.activity_to_answer_where_dm)
    fun channelName(name: String, type: String): String =
        if (type.equals("dm", ignoreCase = true)) dmLabel else "#$name"
    return when (conversation.type.lowercase()) {
        "dm" -> dmLabel
        "thread" ->
            conversation.parent?.let { parent ->
                stringResource(Res.string.activity_to_answer_where_thread, channelName(parent.name, parent.type))
            } ?: stringResource(Res.string.activity_to_answer_where_thread_alone)
        "task" ->
            conversation.parent?.let { parent ->
                stringResource(Res.string.activity_to_answer_where_task, channelName(parent.name, parent.type))
            } ?: stringResource(Res.string.activity_to_answer_where_task_alone)
        else -> conversation.name
    }
}

@Composable
private fun ToAnswerWhereIcon(
    conversationType: String,
    channelGlyph: RaftChannelKindGlyph? = null,
) {
    when (conversationType.lowercase()) {
        "dm" -> RaftConversationKindIcon(RaftConversationKindGlyph.DirectMessage, size = 12.dp)
        "thread" -> RaftConversationKindIcon(RaftConversationKindGlyph.Thread, size = 12.dp)
        "task" -> RaftContentLucideIcon(RaftLucideIconName.ListTodo, size = 12.dp)
        else -> {
            val glyph = channelGlyph ?: raftChannelKindGlyph(conversationType)
            RaftContentLucideIcon(glyph.iconName, size = 12.dp)
        }
    }
}

private fun ToAnswerCardKind.iconName(): RaftLucideIconName =
    when (this) {
        ToAnswerCardKind.Question -> RaftLucideIconName.CircleQuestionMark
        ToAnswerCardKind.Confirm -> RaftLucideIconName.CircleCheckBig
        ToAnswerCardKind.Request -> RaftLucideIconName.KeyRound
    }

@Composable
private fun ToAnswerCardKind.localizedLabel(): String =
    when (this) {
        ToAnswerCardKind.Question -> stringResource(Res.string.activity_to_answer_kind_question)
        ToAnswerCardKind.Confirm -> stringResource(Res.string.activity_to_answer_kind_confirm)
        ToAnswerCardKind.Request -> stringResource(Res.string.activity_to_answer_kind_request)
    }

/**
 * The "To answer" list under Activity's toolbar (web `ToAnswerList`): open cards grouped by day,
 * or loading / error+retry / empty state.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ActivityToAnswerList(
    state: SharedToAnswerState,
    pullRefreshing: Boolean,
    timeContext: RaftTimeContext?,
    listState: LazyListState = rememberLazyListState(),
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    onOpenItem: (ToAnswerItem) -> Unit,
    onRetry: () -> Unit,
    onPullRefresh: () -> Unit,
    onSilentRefresh: () -> Unit = {},
    modifier: Modifier = Modifier,
    selectedMessageId: String? = null,
    onCopyLink: ((ToAnswerItem) -> Unit)? = null,
    onCloseCard: ((ToAnswerItem) -> Unit)? = null,
    closingMessageIds: Set<String> = emptySet(),
    active: Boolean = true,
    serverPublicPageLive: Boolean = false,
) {
    RaftScrollFrameSignalEffect(list = "activity") { active && listState.isScrollInProgress }
    val layout = activityRowLayout
    val edge = activityColumnMargin(RaftTheme.scale, RaftTheme.pointerInput)
    val undoScope = rememberCoroutineScope()
    val latestEnded by rememberUpdatedState(state.ended)
    val latestOnOpenItem by rememberUpdatedState(onOpenItem)
    val latestOnCopyLink by rememberUpdatedState(onCopyLink)
    val latestOnCloseCard by rememberUpdatedState(onCloseCard)
    val closeController =
        remember(state.serverId) {
            ToAnswerPendingCloseController(
                scope = undoScope,
                isEnded = { id -> id in latestEnded },
                onCommit = { item -> latestOnCloseCard?.invoke(item) },
            )
        }
    LaunchedEffect(state.ended) {
        closeController.cancelEnded(state.ended.keys)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(closeController, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) closeController.flushAll() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            closeController.flushAll()
        }
    }
    var activeMenuMessageId by remember(state.serverId) { mutableStateOf<String?>(null) }
    var menuAnchor by remember(state.serverId) { mutableStateOf<RaftPopoverAnchor?>(null) }
    val activeMenuItem = activeMenuMessageId?.let { id -> state.items.firstOrNull { it.messageId == id } }
    LaunchedEffect(activeMenuMessageId, activeMenuItem) {
        if (activeMenuMessageId != null && activeMenuItem == null) {
            activeMenuMessageId = null
            menuAnchor = null
        }
    }
    fun runRowAction(item: ToAnswerItem, actionId: String) {
        when (actionId) {
            TO_ANSWER_MENU_ACTION_OPEN -> latestOnOpenItem(item)
            TO_ANSWER_MENU_ACTION_COPY_LINK -> latestOnCopyLink?.invoke(item)
            TO_ANSWER_MENU_ACTION_CLOSE_CARD -> {
                if (latestOnCloseCard != null && canCloseToAnswerItem(item) && item.messageId !in latestEnded) {
                    closeController.start(item)
                }
            }
        }
    }
    fun openRowMenu(item: ToAnswerItem, anchor: RaftPopoverAnchor) {
        RaftProductEvents.activityActionSelected(RaftActivityAction.OpenMenu, RaftActivityActionSurface.RowMenu)
        activeMenuMessageId = item.messageId
        menuAnchor = anchor
    }
    val initialLoading = state.items.isEmpty() && (state.status == ToAnswerStatus.Loading || state.status == ToAnswerStatus.Idle)
    if (initialLoading) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            RaftCenteredLoading()
        }
        return
    }
    if (state.items.isEmpty() && state.status == ToAnswerStatus.Failed) {
        val pullMode = rememberRaftRealtimePagePullToRefreshMode(pageEnabled = !initialLoading)
        RaftPullToRefresh(
            isRefreshing = pullRefreshing,
            onRefresh = onPullRefresh,
            modifier = modifier.fillMaxSize(),
            enabled = pullMode.enabled,
            silent = pullMode.silent,
            onSilentRefresh = onSilentRefresh,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .raftSafeAreaHorizontalPadding()
                        .padding(horizontal = edge, vertical = 12.dp),
            ) {
                RaftBanner(
                    description = stringResource(Res.string.inbox_error_load_activity),
                    status = RaftBannerStatus.Warning,
                    modifier = Modifier.testTag("to-answer-load-failed"),
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.common_retry),
                            onClick = onRetry,
                            size = RaftButtonSize.Md,
                            variant = RaftButtonVariant.Default,
                        )
                    },
                )
            }
        }
        return
    }
    if (state.items.isEmpty()) {
        val pullMode = rememberRaftRealtimePagePullToRefreshMode(pageEnabled = !initialLoading)
        RaftPullToRefresh(
            isRefreshing = pullRefreshing,
            onRefresh = onPullRefresh,
            modifier = modifier.fillMaxSize(),
            enabled = pullMode.enabled,
            silent = pullMode.silent,
            onSilentRefresh = onSilentRefresh,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = bottomContentPadding),
                contentAlignment = Alignment.Center,
            ) {
                RaftEmptyState(
                    title = stringResource(Res.string.activity_to_answer_empty_title),
                    description = stringResource(Res.string.activity_to_answer_empty_description),
                    icon = { RaftContentLucideIcon(ActivityToAnswerFilterIcon, size = RaftEmptyStateDefaults.IconSize) },
                    modifier = Modifier.testTag("to-answer-empty"),
                )
            }
        }
        return
    }
    val dayTimeContext = currentRaftDateTimeContext(timeContext)
    val dayGroups = remember(state.items, dayTimeContext) { groupItemsByActivityDay(state.items, dayTimeContext) { it.createdAt } }
    val nowEpochMillis = remember(timeContext?.nowEpochMillis, dayTimeContext?.nowEpochMillis, state.items) {
        timeContext?.nowEpochMillis ?: dayTimeContext?.nowEpochMillis ?: Clock.System.now().toEpochMilliseconds()
    }
    val displayLocale = rememberActionCardDisplayLocale()
    val listBackground = RaftColor.SurfaceWhite
    val waitingCloseIds = closeController.waitingIds
    Box(modifier = modifier.fillMaxSize()) {
        val pullMode = rememberRaftRealtimePagePullToRefreshMode(pageEnabled = !initialLoading)
        RaftPullToRefresh(
            isRefreshing = pullRefreshing,
            onRefresh = onPullRefresh,
            modifier = Modifier.fillMaxSize(),
            enabled = pullMode.enabled,
            silent = pullMode.silent,
            onSilentRefresh = onSilentRefresh,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("to-answer-list"),
                contentPadding = PaddingValues(top = layout.listTop, bottom = bottomContentPadding),
                verticalArrangement = Arrangement.spacedBy(layout.rowGap),
            ) {
                dayGroups.forEachIndexed { groupIndex, group ->
                    val label = group.label
                    if (label != null) {
                        stickyHeader(key = "to_answer_${group.key}", contentType = "to_answer_day_heading") {
                            ActivityDayHeading(
                                label = label,
                                first = groupIndex == 0,
                                background = listBackground,
                                modifier = Modifier.testTag("inbox-day-heading"),
                                horizontalPadding = layout.contentEdge,
                            )
                        }
                    }
                    items(
                        items = group.rows,
                        key = { row -> "to_answer:${row.messageId}" },
                        contentType = { "to_answer_row" },
                    ) { item ->
                        val rowEnded = state.ended[item.messageId]
                        val rowCloseWaiting = item.messageId in waitingCloseIds
                        val rowClosing = item.messageId in closingMessageIds
                        val rowActionIds =
                            toAnswerRowMenuActionIds(
                                item = item,
                                ended = rowEnded,
                                closeWaiting = rowCloseWaiting,
                                closing = rowClosing,
                                hasCopyLink = onCopyLink != null,
                                hasCloseCard = onCloseCard != null,
                            )
                        ActivityToAnswerRow(
                            item = item,
                            ended = rowEnded,
                            timeContext = timeContext,
                            nowEpochMillis = nowEpochMillis,
                            displayLocale = displayLocale,
                            serverId = state.serverId,
                            serverPublicPageLive = serverPublicPageLive,
                            layout = layout,
                            onOpen = onOpenItem,
                            selected = item.messageId == selectedMessageId,
                            menuOpen = activeMenuMessageId == item.messageId,
                            captureMenuAnchor = !listState.isScrollInProgress,
                            closeWaiting = rowCloseWaiting,
                            closing = rowClosing,
                            accessibilityActionIds = rowActionIds,
                            onOpenMenu = { anchor -> openRowMenu(item, anchor) },
                            onAccessibilityAction = { actionId -> runRowAction(item, actionId) },
                            onUndoClose = { closeController.undo(item.messageId) },
                        )
                    }
                }
            }
        }
        activeMenuItem?.let { item ->
            val resolvedAnchor = menuAnchor ?: return@let
            val actionIds =
                toAnswerRowMenuActionIds(
                    item = item,
                    ended = state.ended[item.messageId],
                    closeWaiting = item.messageId in waitingCloseIds,
                    closing = item.messageId in closingMessageIds,
                    hasCopyLink = onCopyLink != null,
                    hasCloseCard = onCloseCard != null,
                )
            val labels = actionIds.associateWith { actionId -> toAnswerRowActionLabel(actionId) }
            RaftBaseMenuOverlay(
                anchor = resolvedAnchor,
                items = toAnswerRowMenuItems(actionIds) { actionId -> labels.getValue(actionId) },
                selectedId = "",
                onDismiss = {
                    activeMenuMessageId = null
                    menuAnchor = null
                },
                onSelect = { actionId ->
                    activeMenuMessageId = null
                    menuAnchor = null
                    runRowAction(item, actionId)
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityToAnswerRow(
    item: ToAnswerItem,
    ended: ToAnswerEnded?,
    timeContext: RaftTimeContext?,
    nowEpochMillis: Long,
    displayLocale: String,
    serverId: String? = null,
    serverPublicPageLive: Boolean = false,
    layout: ActivityRowLayout = activityRowLayout,
    onOpen: (ToAnswerItem) -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    menuOpen: Boolean = false,
    captureMenuAnchor: Boolean = true,
    closeWaiting: Boolean = false,
    closing: Boolean = false,
    accessibilityActionIds: List<String> = emptyList(),
    onOpenMenu: ((RaftPopoverAnchor) -> Unit)? = null,
    onAccessibilityAction: ((String) -> Unit)? = null,
    onUndoClose: (() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val rowAlpha by animateFloatAsState(
        targetValue = if (ended != null) 0.55f else 1f,
        animationSpec = tween(durationMillis = 700),
        label = "to_answer_row_alpha",
    )
    var pressed by remember(item.messageId) { mutableStateOf(false) }
    val hoverSource = rememberRaftInteractionSource()
    val hover = rememberRaftStateOverlay(hoverSource, RaftHoverTier.Cell, selected = selected || menuOpen || pressed)
    var pointerHovering by remember(item.messageId) { mutableStateOf(false) }
    val secondaryAnchor = remember(item.messageId) { RaftLiveRootAnchorRef(identity = "to-answer-secondary:${item.messageId}") }
    val latestOnOpen by rememberUpdatedState(onOpen)
    val latestOnOpenMenu by rememberUpdatedState(onOpenMenu)
    val latestOnAccessibilityAction by rememberUpdatedState(onAccessibilityAction)
    val openLabel = stringResource(Res.string.activity_to_answer_menu_open)
    val accessibilityActions =
        if (onAccessibilityAction != null) {
            accessibilityActionIds.map { actionId ->
                CustomAccessibilityAction(toAnswerRowActionLabel(actionId)) {
                    latestOnAccessibilityAction?.invoke(actionId)
                    true
                }
            }
        } else {
            emptyList()
        }
    val requesterName = item.requester?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.activity_to_answer_requester_gone)
    val convTypeLower = item.conversation.type.lowercase()
    val canonicalTargetId =
        when (convTypeLower) {
            "dm" -> null
            "thread",
            "task" ->
                item.conversation.parent
                    ?.takeIf { !it.type.equals("dm", ignoreCase = true) }
                    ?.id
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            else -> item.conversation.id.trim().takeIf { it.isNotEmpty() }
        }
    val fallbackName =
        if (convTypeLower == "thread" || convTypeLower == "task") {
            item.conversation.parent?.name.orEmpty()
        } else {
            item.conversation.name
        }
    val fallbackType =
        if (convTypeLower == "thread" || convTypeLower == "task") {
            item.conversation.parent?.type
        } else {
            item.conversation.type
        }
    val isLoungeConversation = build.raft.app.data.isAgentLoungeSlug(fallbackName)
    val canonicalEntity =
        if (serverId != null && canonicalTargetId != null && !isLoungeConversation) {
            rememberChannelEntity(serverId = serverId, channelId = canonicalTargetId)
        } else {
            null
        }
    val canonicalChannelDisplay =
        if (
            serverId != null &&
            canonicalTargetId != null &&
            !isLoungeConversation &&
            canonicalEntity?.loungeAgentId == null &&
            !build.raft.app.data.isAgentLoungeSlug(canonicalEntity?.name)
        ) {
            rememberChannelDisplay(
                serverId = serverId,
                channelId = canonicalTargetId,
                fallbackName = fallbackName,
                fallbackType = fallbackType,
            ).takeUnless { build.raft.app.data.isAgentLoungeSlug(it.name) }
        } else {
            null
        }
    val resolvedConversation =
        if (canonicalChannelDisplay != null && (canonicalChannelDisplay.isCanonicalLoaded || canonicalChannelDisplay.name.isNotBlank())) {
            when (convTypeLower) {
                "thread",
                "task" -> {
                    val parent = item.conversation.parent
                    if (parent != null) {
                        item.conversation.copy(
                            parent =
                                parent.copy(
                                    name = canonicalChannelDisplay.name.ifBlank { parent.name },
                                    type = canonicalChannelDisplay.channelType,
                                ),
                        )
                    } else {
                        item.conversation
                    }
                }
                else ->
                    item.conversation.copy(
                        name = canonicalChannelDisplay.name.ifBlank { item.conversation.name },
                        type = canonicalChannelDisplay.channelType,
                    )
            }
        } else {
            item.conversation
        }
    val resolvedChannelGlyph =
        if (canonicalChannelDisplay != null && convTypeLower != "dm" && convTypeLower != "thread" && convTypeLower != "task") {
            canonicalChannelDisplay.kindGlyph(serverPublicPageLive)
        } else {
            null
        }
    val whereText = toAnswerWhereLabel(resolvedConversation)
    val kindLabel = item.kind.localizedLabel()
    val addresseeLabel =
        when (item.addressee) {
            ToAnswerAddressee.You -> stringResource(Res.string.activity_to_answer_asks_you)
            ToAnswerAddressee.Anyone -> stringResource(Res.string.activity_to_answer_anyone)
        }
    val moreQuestionsLabel =
        if (item.moreQuestions > 0) {
            stringResource(Res.string.activity_to_answer_more_questions, item.moreQuestions)
        } else {
            null
        }
    val daysLeft = remember(item.expiresAt, nowEpochMillis) { toAnswerDaysLeft(item.expiresAt, nowEpochMillis) }
    val expiresLabel =
        if (item.kind == ToAnswerCardKind.Request && daysLeft != null && daysLeft in 1..30) {
            toAnswerExpiresInText(daysLeft, displayLocale)
        } else {
            null
        }
    val endedText = ended?.let { toAnswerEndedLine(it) }
    val requestTitle = item.requestTitle
    val bodyText =
        if (endedText != null) {
            endedText
        } else if (item.kind == ToAnswerCardKind.Request && requestTitle != null) {
            val localizedTitle = renderActionCardMsgText(requestTitle, displayLocale)
            val note = item.text?.takeIf { it.isNotBlank() }
            if (note != null) {
                stringResource(Res.string.activity_to_answer_request_with_note, localizedTitle, note)
            } else {
                localizedTitle
            }
        } else {
            item.text.orEmpty()
        }
    val liveTimeContext = currentRaftTimeContext(timeContext)
    val rowTime = remember(item.createdAt, liveTimeContext) { activityRowTime(item.createdAt, liveTimeContext) }
    val timeWords = rowTime?.words()
    val accessibleName =
        listOfNotNull(
            requesterName,
            whereText.takeIf { it.isNotBlank() },
            bodyText.takeIf { it.isNotBlank() },
            kindLabel,
            addresseeLabel,
            moreQuestionsLabel,
            expiresLabel,
            timeWords,
        ).joinToString(", ")

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .alpha(rowAlpha)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = layout.shapeInset)
                .then(
                    when {
                        selected -> Modifier.background(colors.infoSoft, layout.shape)
                        menuOpen -> Modifier.background(colors.fillSubtle, layout.shape)
                        pressed -> Modifier.background(colors.fillMedium, layout.shape)
                        else -> Modifier
                    }
                )
                .raftStateOverlay(hover, layout.shape)
                .raftPointerHover(hoverSource)
                .raftPointerHoverPosition { position -> pointerHovering = position != null }
                .then(
                    if (captureMenuAnchor && onOpenMenu != null) {
                        Modifier.raftCaptureLiveRootAnchor(secondaryAnchor)
                    } else {
                        Modifier
                    }
                )
                .pointerInput(item.messageId, onOpenMenu != null) {
                    if (onOpenMenu == null) return@pointerInput
                    awaitEachGesture {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val press = event.changes.firstOrNull() ?: return@awaitEachGesture
                        if (!event.buttons.isSecondaryPressed || !event.changes.all { it.changedToDownIgnoreConsumed() }) {
                            return@awaitEachGesture
                        }
                        event.changes.forEach { it.consume() }
                        secondaryAnchor.resolve(RaftPopoverLocalPoint.Exact(press.position))?.let { anchor ->
                            latestOnOpenMenu?.invoke(anchor)
                        }
                        while (true) {
                            val next = awaitPointerEvent(PointerEventPass.Initial)
                            next.changes.forEach { it.consume() }
                            if (next.changes.none { it.pressed }) break
                        }
                    }
                }
                .activityRowGestures(
                    gestureKey = "to-answer:${item.messageId}",
                    captureMenuAnchor = captureMenuAnchor && onOpenMenu != null,
                    onClick = { latestOnOpen(item) },
                    onOpenMenu = { anchor -> latestOnOpenMenu?.invoke(anchor) },
                    onPressedChange = { pressed = it },
                )
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    semanticsSelected = selected
                    contentDescription = accessibleName
                    onClick(label = openLabel) {
                        latestOnOpen(item)
                        true
                    }
                    if (accessibilityActions.isNotEmpty()) customActions = accessibilityActions
                }
                .testTag("to-answer-row"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = layout.minHeight)
                    .padding(horizontal = layout.contentPadX, vertical = layout.padY),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(modifier = Modifier.padding(top = layout.leadingTopPadding)) {
                RaftInboxItemLeading {
                    ActivityMemberFace(
                        identity =
                            ActivitySenderAvatarIdentity(
                                senderKind =
                                    when (item.requester?.type) {
                                        ToAnswerRequesterType.Agent -> MemberKind.Agent
                                        ToAnswerRequesterType.User, null -> MemberKind.Human
                                    },
                                avatarWireValue = null,
                                label = "",
                                senderId = item.requester?.id,
                            ),
                        avatarSize = ToAnswerLeadingAvatar,
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.testTag("to-answer-where"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundHint) {
                        ToAnswerWhereIcon(resolvedConversation.type, channelGlyph = resolvedChannelGlyph)
                    }
                    RaftText(
                        text = whereText,
                        style = typography.caption,
                        color = colors.foregroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = requesterName,
                        modifier = Modifier.weight(1f, fill = false),
                        style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (rowTime != null) {
                        if (rowTime.shown(RaftTheme.pointerInput, pointerHovering = pointerHovering)) {
                            Spacer(Modifier.width(8.dp))
                            RaftText(
                                text = rowTime.shownLabel(),
                                modifier = Modifier.testTag("to-answer-time"),
                                style = typography.monoMeta.copy(fontFeatureSettings = "tnum"),
                                color = colors.foregroundHint,
                                maxLines = 1,
                            )
                        }
                    } else if (item.createdAt.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        RaftRelativeTimestampText(
                            value = item.createdAt,
                            timeContext = liveTimeContext ?: timeContext,
                            style = typography.monoMeta.copy(fontFeatureSettings = "tnum"),
                            color = colors.foregroundHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            clampFuture = true,
                            toggleEnabled = false,
                            modifier = Modifier.testTag("to-answer-time"),
                        )
                    }
                }
                if (endedText != null) {
                    Row(
                        modifier = Modifier.testTag("to-answer-body"),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundMuted) {
                            RaftContentLucideIcon(RaftLucideIconName.Check, size = 14.dp)
                        }
                        RaftText(
                            text = endedText,
                            modifier = Modifier.testTag("to-answer-ended"),
                            style = typography.callout,
                            color = colors.foregroundMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (bodyText.isNotEmpty()) {
                    RaftText(
                        text = bodyText,
                        modifier = Modifier.testTag("to-answer-body"),
                        style = typography.callout,
                        color = colors.foregroundMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RaftBadge(
                        text = kindLabel,
                        appearance = RaftBadgeAppearance.Soft,
                        variant = RaftBadgeVariant.Default,
                        icon = { RaftContentLucideIcon(item.kind.iconName(), size = 14.dp) },
                    )
                    if (item.addressee == ToAnswerAddressee.You) {
                        RaftBadge(
                            text = addresseeLabel,
                            variant = RaftBadgeVariant.You,
                            icon = { RaftContentLucideIcon(RaftLucideIconName.AtSign, size = 13.dp) },
                            modifier = Modifier.testTag("to-answer-you"),
                        )
                    } else {
                        RaftBadge(
                            text = addresseeLabel,
                            appearance = RaftBadgeAppearance.Soft,
                            variant = RaftBadgeVariant.Muted,
                            icon = { RaftContentLucideIcon(RaftLucideIconName.Users, size = 14.dp) },
                            modifier = Modifier.testTag("to-answer-anyone"),
                        )
                    }
                    if (moreQuestionsLabel != null) {
                        RaftBadge(
                            text = moreQuestionsLabel,
                            appearance = RaftBadgeAppearance.Outline,
                        )
                    }
                    if (expiresLabel != null) {
                        Box(
                            modifier = Modifier.heightIn(min = 20.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            RaftText(
                                text = expiresLabel,
                                style = typography.caption,
                                color = colors.foregroundHint,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if ((closeWaiting || closing) && ended == null) {
                    Row(
                        modifier =
                            Modifier
                                .padding(top = 4.dp)
                                .testTag(TO_ANSWER_CLOSING_ROW_TAG)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftText(
                            text = stringResource(Res.string.thread_action_card_status_closed),
                            style = typography.callout,
                            color = colors.foregroundMuted,
                        )
                        if (closeWaiting) {
                            RaftButton(
                                size = RaftButtonSize.Compact,
                                text = stringResource(Res.string.action_card_question_undo),
                                onClick = { onUndoClose?.invoke() },
                                modifier = Modifier.testTag(TO_ANSWER_CLOSING_UNDO_TAG),
                            )
                        }
                    }
                }
            }
        }
    }
}
