@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.thread

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import build.raft.app.RaftCoreInternalApi
import build.raft.app.shell.LocalRaftAppShellTopBar
import build.raft.app.data.MOBILE_THREAD_OPEN_TRACE_NAME
import build.raft.app.data.MessageQuoteSegment
import build.raft.app.data.ProcessRaftDatetimeFoundationOwner
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.RaftClientTraceEvents
import build.raft.app.data.ServerFeatureFlagSnapshot
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.messageCardRevisionOf
import build.raft.app.data.parseMessageQuoteSegments
import build.raft.app.links.planRaftMessageLinks
import build.raft.app.model.ServerId
import build.raft.app.data.defaultTraceSampleRate
import build.raft.app.data.resolveTraceSampleRate
import build.raft.app.data.traceSampleEvaluations
import build.raft.app.data.traceSampled
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.messages
import build.raft.app.nav.LocalRaftStackPageInMotion
import build.raft.app.nav.LocalRaftStackPageLeaving
import build.raft.app.network.RaftAppIdentityRegistry
import build.raft.app.offset
import kotlinx.coroutines.launch

/** `mobile.thread_open`'s rate for this open: flags first, then the App default (RaftTraceSampling.kt). */
internal fun threadOpenTraceSampleRate(
    flags: ServerFeatureFlagSnapshot,
    fallback: Double = defaultTraceSampleRate(),
): Double = resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, flags.traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), fallback)

private class ThreadOpenTraceHolder {
    var leaving = false
}

/**
 * One sampling decision per open ([openKey]: the list's thread instance). Not sampled (or rate 0):
 * null, and nothing is installed anywhere. A new [openKey] on the same list ends the previous
 * session as superseded; the list leaving composition ends it as left. Either way it is reported.
 */
@Composable
internal fun rememberThreadOpenTraceSession(
    openKey: String?,
    surfaceKind: String,
    openKind: String,
    flags: () -> ServerFeatureFlagSnapshot,
    serverId: () -> String?,
    log: (String) -> Unit,
    appBuild: String? = null,
    layoutMode: String? = null,
): ThreadOpenTraceSession? {
    val holder = remember { ThreadOpenTraceHolder() }
    val session =
        remember(openKey) {
            if (openKey.isNullOrBlank()) return@remember null
            val rate = runCatching { threadOpenTraceSampleRate(flags()) }.getOrDefault(0.0)
            if (!traceSampled(rate)) return@remember null
            ThreadOpenTraceSession(
                surfaceKind = surfaceKind,
                openKind = openKind,
                sampleRate = rate,
                recordCondition = "trace_sample",
                viewKey = openKey,
                nowEpochMs = ProcessRaftDatetimeFoundationOwner::nowEpochMillis,
                appBuild = appBuild,
                layoutMode = layoutMode,
            )
        }
    val currentServerId = rememberUpdatedState(serverId)
    val currentLog = rememberUpdatedState(log)
    DisposableEffect(session) {
        session?.reporter = { ended -> reportThreadOpenTrace(ended, currentServerId.value(), currentLog.value) }
        onDispose {
            session?.finishAndReport(if (holder.leaving) ThreadOpenEnd.Left else ThreadOpenEnd.Superseded)
        }
    }
    // Declared after the session's effect, so it is disposed first when the page leaves composition.
    DisposableEffect(holder) { onDispose { holder.leaving = true } }
    return session
}

/**
 * The open trace of a thread message list (ThreadMessagesListContent): one sampling decision per
 * [openKey] (the list's thread instance), and the recorder when sampled. [positioned]: the initial
 * bottom anchor is done and no focused-message anchor is pending.
 */
@Composable
internal fun ThreadMessagesListOpenTrace(
    openKey: String,
    slice: ThreadTimelineSlice,
    /** The list's message-row keys for [slice] (ThreadMessageListKeys.kt). */
    messageListKeys: ThreadMessageListKeys,
    /** The list's open gap hold (ThreadOpenGapHold.kt), null when the list has none. */
    gapHold: ThreadOpenGapHold? = null,
    backgroundRefreshing: Boolean,
    visibleLoadingPlaceholderCount: Int = 0,
    listState: ThreadListViewport,
    flags: SharedServerFeatureFlags,
    /** The shell's server, read until the page knows the viewer's (the first frames of a cold open). */
    initialServerId: String?,
    messageBodyFontSize: Int,
    log: (String) -> Unit,
    positioned: () -> Boolean,
) {
    val viewerServerId =
        (LocalThreadViewerServerId.current ?: initialServerId)?.trim()?.takeIf { it.isNotBlank() }
    val layoutMode = if (LocalRaftAppShellTopBar.current != null) "wide" else "narrow"
    val appBuild =
        runCatching { RaftAppIdentityRegistry.current()?.buildNumber }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val session =
        rememberThreadOpenTraceSession(
            openKey = openKey,
            surfaceKind = slice.surfaceKind,
            openKind = if (slice.focusedMessageId.isNullOrBlank()) "latest" else "focused",
            flags = { flags.traceSampleSnapshotFor(viewerServerId?.let(::ServerId)) },
            serverId = { viewerServerId },
            log = log,
            appBuild = appBuild,
            layoutMode = layoutMode,
        ) ?: return
    val fontScale = LocalDensity.current.fontScale
    val currentSlice = rememberUpdatedState(slice)
    val currentKeys = rememberUpdatedState(messageListKeys)
    val artifactLinkHost = LocalThreadAppLinkPreviewHost.current?.artifacts
    val resolveRowKind =
        remember(artifactLinkHost) {
            { key: Any ->
                val appHosts = artifactLinkHost?.appHosts?.value?.takeIf { it.isNotEmpty() } ?: RaftClientConfigAppHosts.current
                threadOpenShiftRowKindForKey(
                    key,
                    currentSlice.value,
                    appHosts,
                    messageId = currentKeys.value.messageIdByKey[key],
                )
            }
        }
    val resolveMessageId = remember { { key: Any -> currentKeys.value.messageIdByKey[key] } }
    val messagesNewerThan =
        remember {
            { messageId: String ->
                val messages = currentSlice.value.messages
                val index = messages.indexOfLast { it.id == messageId }
                if (index < 0) -1 else messages.size - 1 - index
            }
        }
    ThreadOpenShiftRecorderEffect(
        session = session,
        listState = listState,
        typeScaleKey = (fontScale * 100f).toInt() * 31 + messageBodyFontSize,
        rowKindForKey = resolveRowKind,
        messageIdForKey = resolveMessageId,
    ) { inputs ->
        inputs.positioned = positioned()
        inputs.status = slice.status
        inputs.originStatus = slice.originStatus
        inputs.messageRows = slice.messages.size
        inputs.durableLastKnown = slice.durableLastKnown
        inputs.durableSeedOnly =
            slice.durableLastKnown && slice.durableStandInSource == ThreadDurableStandInSource.ActivitySeedOnly
        inputs.durableSeedAppended =
            slice.durableLastKnown && slice.durableStandInSource == ThreadDurableStandInSource.DurableWithAppendedSeed
        inputs.backgroundRefreshing = backgroundRefreshing
        inputs.mainLoadFailed = slice.mainLoadFailed
        inputs.visibleLoadingPlaceholderCount = visibleLoadingPlaceholderCount
        inputs.hasOriginContent = slice.originMessage != null
        inputs.newestMessageId = slice.messages.lastOrNull()?.id
        inputs.messagesNewerThan = messagesNewerThan
        inputs.heldKeyRows = messageListKeys.heldKeyRows
        inputs.tailGapKnown = slice.isStaleStandIn() || gapHold?.sawTailGap == true
        inputs.revealHeldMs = gapHold?.heldMs ?: 0L
        inputs.gapHoldEnd = gapHold?.end
    }
}

private const val ThreadMessageListKeyPrefix = "thread-page:"
private const val ThreadMessageRandomKeyPrefix = "random:"

/**
 * Persistent non-content sentinels in the thread list that can stay visible across a full-page
 * content swap without meaning any message row overlapped.
 */
internal fun isThreadOpenPersistentChromeKey(key: Any): Boolean =
    key == ThreadBottomScrollPaddingListItemKey ||
        key == ThreadOlderMessagesListItemKey ||
        key == ThreadNewerMessagesListItemKey

/**
 * Classifies a resized message list item key against the current [slice] into a bounded
 * [ThreadOpenShiftRowKind] value. Invoked only on shift frames where `rows_resized > 0`.
 */
internal fun threadOpenShiftRowKindForKey(
    key: Any,
    slice: ThreadTimelineSlice,
    appHosts: Collection<String> = RaftClientConfigAppHosts.current,
    /** The message the row shows, from the list's keys (a held key need not match the message's fields). */
    messageId: String? = null,
): String {
    if (key == ThreadOriginListItemKey) {
        return slice.originMessage?.let { classifyThreadOpenShiftMessageRowKind(it, appHosts) }
            ?: ThreadOpenShiftRowKind.ChromeOriginPlaceholder
    }
    when (key) {
        ThreadBottomScrollPaddingListItemKey -> return ThreadOpenShiftRowKind.ChromeBottomPadding
        ThreadOlderMessagesListItemKey -> return ThreadOpenShiftRowKind.ChromeOlderBoundary
        ThreadNewerMessagesListItemKey -> return ThreadOpenShiftRowKind.ChromeNewerBoundary
        ThreadReplyEmptyListItemKey,
        ThreadReplyLoadingListItemKey -> return ThreadOpenShiftRowKind.ChromeLoadingEmpty
    }
    messageId?.let { id -> slice.messages.lastOrNull { it.id == id } }?.let { message ->
        return classifyThreadOpenShiftMessageRowKind(message, appHosts)
    }
    val keyString = key as? String ?: return ThreadOpenShiftRowKind.Unknown
    if (!keyString.startsWith(ThreadMessageListKeyPrefix)) return ThreadOpenShiftRowKind.Unknown
    val suffix = keyString.removePrefix(ThreadMessageListKeyPrefix)
    val message =
        if (suffix.startsWith(ThreadMessageRandomKeyPrefix)) {
            val randomId = suffix.removePrefix(ThreadMessageRandomKeyPrefix)
            slice.messages.lastOrNull { it.randomId?.trim() == randomId }
                ?: slice.messages.lastOrNull { it.id == suffix }
        } else {
            slice.messages.lastOrNull { it.id == suffix }
        }
    return message?.let { classifyThreadOpenShiftMessageRowKind(it, appHosts) } ?: ThreadOpenShiftRowKind.Unknown
}

/**
 * Classifies one message row using late-expansion precedence so a mixed message (e.g. prose +
 * Artifact link or image) records the content type most likely to arrive late and grow height:
 * `artifact_card > action_card > message_card > media > file > quote_reply > system > text`.
 */
internal fun classifyThreadOpenShiftMessageRowKind(
    message: RaftThreadMessageItem,
    appHosts: Collection<String> = RaftClientConfigAppHosts.current,
): String {
    val linkPlan = planRaftMessageLinks(message.body, appHosts)
    if (linkPlan.objectCards.isNotEmpty()) return ThreadOpenShiftRowKind.ArtifactCard
    if (message.threadActionCard() != null) return ThreadOpenShiftRowKind.ActionCard
    if (messageCardRevisionOf(message.metadata) != null || linkPlan.appLinks.isNotEmpty()) {
        return ThreadOpenShiftRowKind.MessageCard
    }
    if (message.attachments.any { it.isImageAttachment() || it.isPreviewableVideoAttachment() }) {
        return ThreadOpenShiftRowKind.Media
    }
    if (message.attachments.isNotEmpty()) return ThreadOpenShiftRowKind.File
    if (
        !message.resolvedQuotes.isNullOrEmpty() ||
            !message.quoteStatuses.isNullOrEmpty() ||
            message.forwardBundle != null ||
            message.commentRef != null ||
            (message.body.contains("msg=") && parseMessageQuoteSegments(message.body).any { it is MessageQuoteSegment.QuoteBlock })
    ) {
        return ThreadOpenShiftRowKind.QuoteReply
    }
    if (message.isSystemMessage()) return ThreadOpenShiftRowKind.System
    return ThreadOpenShiftRowKind.Text
}

/** Log lines (every build) and the upload (privacy mode permitting, in the sender). Once per session. */
internal fun reportThreadOpenTrace(session: ThreadOpenTraceSession, serverId: String?, log: (String) -> Unit) {
    if (!session.claimReport()) return
    val server = serverId?.takeIf { it.isNotBlank() }
    runCatching { session.diagnosticsLines(uploaded = server != null).forEach(log) }
    if (server == null) return
    runCatching {
        val (span, events) = session.traceRecords()
        RaftClientTraceEvents.emitSpan(server, span, events)
    }
}

/** [ThreadOpenFrameRows] over the raw list layout of this frame, read in place. */
private class LazyListFrameRows : ThreadOpenFrameRows {
    var info: LazyListLayoutInfo? = null
    var resolveRowKind: ((Any) -> String)? = null
    var resolveMessageId: ((Any) -> String?)? = null

    // Non-null reads only: a nullable value class (IntSize?) would box every frame.
    override val count: Int
        get() = info?.visibleItemsInfo?.size ?: 0
    override val totalItems: Int
        get() = info?.totalItemsCount ?: 0
    override val viewportWidth: Int
        get() {
            val current = info ?: return 0
            return current.viewportSize.width
        }
    override val viewportHeight: Int
        get() {
            val current = info ?: return 0
            return current.viewportSize.height
        }
    override val contentPadding: Int
        get() {
            val current = info ?: return 0
            return current.beforeContentPadding + current.afterContentPadding
        }

    override fun key(index: Int): Any = info!!.visibleItemsInfo[index].key

    override fun offset(index: Int): Int = info!!.visibleItemsInfo[index].offset

    override fun size(index: Int): Int = info!!.visibleItemsInfo[index].size

    override fun rowKind(key: Any): String = resolveRowKind?.invoke(key) ?: ThreadOpenShiftRowKind.Unknown

    override fun isPersistentChromeKey(key: Any): Boolean = isThreadOpenPersistentChromeKey(key)

    override fun messageId(key: Any): String? = resolveMessageId?.invoke(key)
}

/**
 * The observe-only shift recorder of a thread message list: once per frame it hands the list's
 * layout to [session]; it never scrolls and owns no viewport intent. Installed only for a sampled
 * open; stops when the session ends and reports it.
 *
 * [fill] sets the frame's payload / positioning inputs (called on the frame, reading current state).
 */
@Composable
internal fun ThreadOpenShiftRecorderEffect(
    session: ThreadOpenTraceSession?,
    listState: ThreadListViewport,
    typeScaleKey: Int,
    rowKindForKey: ((Any) -> String)? = null,
    messageIdForKey: ((Any) -> String?)? = null,
    fill: (ThreadOpenFrameInputs) -> Unit,
) {
    if (session == null || session.ended) return
    val density = LocalDensity.current.density
    val inMotion = rememberUpdatedState(LocalRaftStackPageInMotion.current)
    val leaving = rememberUpdatedState(LocalRaftStackPageLeaving.current)
    val currentTypeScale = rememberUpdatedState(typeScaleKey)
    val currentRowKindForKey = rememberUpdatedState(rowKindForKey)
    val currentMessageIdForKey = rememberUpdatedState(messageIdForKey)
    val currentFill = rememberUpdatedState(fill)
    LaunchedEffect(session, listState) {
        val raw: LazyListState = listState.raw
        val startUserNavigationCount = listState.userNavigationCount
        var touched = false
        val drags = launch { raw.interactionSource.interactions.collect { if (it is DragInteraction.Start) touched = true } }
        val rows = LazyListFrameRows()
        val inputs = ThreadOpenFrameInputs()
        try {
            while (!session.ended) {
                withFrameNanos { }
                rows.info = raw.layoutInfo
                rows.resolveRowKind = currentRowKindForKey.value
                rows.resolveMessageId = currentMessageIdForKey.value
                inputs.density = density
                inputs.userTouching = touched || listState.userNavigationCount != startUserNavigationCount
                inputs.pageInMotion = inMotion.value
                inputs.pageLeaving = leaving.value
                inputs.typeScaleKey = currentTypeScale.value
                inputs.ownerScrollCount = listState.ownedScrollCount
                inputs.ownerTag = listState.lastScrollOwnerTag
                inputs.ownerAttempt = listState.lastScrollOwnerAttempt
                currentFill.value(inputs)
                session.onFrame(rows, inputs)
            }
        } finally {
            rows.info = null
            rows.resolveRowKind = null
            rows.resolveMessageId = null
            drags.cancel()
        }
        session.reporter?.invoke(session)
    }
}
