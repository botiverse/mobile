package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.buildThreadLaunchConversationIdentity
import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.agentLoungeConversationRow
import build.raft.app.data.toConversationSummary
import build.raft.app.get
import build.raft.app.isDefaultThreadComposer
import build.raft.app.data.ThreadActionResult
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.map
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.markdown.formatRaftDirectMessagePeerRef
import build.raft.app.markdown.parseRaftDirectMessagePeerRef
import build.raft.app.markdown.RaftLoungeRefAgent
import build.raft.app.markdown.raftLoungeConversationAgentName
import build.raft.app.markdown.resolveRaftLoungeRefAgent
import build.raft.app.markdown.toRaftMarkdownInlineContentIdPrefix
import build.raft.app.messages
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadId
import build.raft.app.model.messageStreamChannelId
import build.raft.app.parsedMemberKindOrNull
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.toRaftTimeContext
import build.raft.app.thread.toThreadLaunchConversationIdentity
import build.raft.app.threadChannelKindWireValue
import build.raft.app.threadParentSurfaceKindOrNull
import build.raft.app.threadStreamChannelId
import build.raft.app.members.toRaftTimeContext
import build.raft.app.toThreadLaunchConversationIdentity
import build.raft.app.traceId
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal data class MarkdownThreadRefTarget(
    val parentMessageId: String,
    val focusedMessageId: String? = null,
    val threadChannelId: String? = null
)

internal fun RaftThreadScreenPayload.asRefreshFailed(
    code: String,
    traceId: String? = null,
    settleActivityPreviews: Boolean = true,
): RaftThreadScreenPayload =
    // artin 10-26: a failed load brings no full message, so a cut Activity seed stops loading
    // once any bounded silent retries are exhausted.
    (if (settleActivityPreviews) withActivityPreviewsSettled() else this).asRefreshFailedSettled(code, traceId)

private fun RaftThreadScreenPayload.asRefreshFailedSettled(
    code: String,
    traceId: String? = null,
): RaftThreadScreenPayload {
    val cleanTraceId = traceId?.takeIf { it.isNotBlank() }
    return if (hasRenderableThreadContent()) {
        copy(status = "content", backgroundRefreshing = false, errorCode = code, errorServerMessage = null, errorTraceId = cleanTraceId)
    } else if (isDurableEmptyStandIn()) {
        // Task #1137: an empty last-known channel survives a transient failure like a non-empty one does.
        copy(backgroundRefreshing = false, errorCode = code, errorServerMessage = null, errorTraceId = cleanTraceId)
    } else {
        copy(status = "error", backgroundRefreshing = false, errorCode = code, errorServerMessage = null, errorTraceId = cleanTraceId)
    }
}

internal fun RaftThreadScreenPayload.asRefreshNoPermission(
    base: RaftThreadScreenPayload,
    code: String,
    serverMessage: String? = null,
    traceId: String? = null,
): RaftThreadScreenPayload =
    withRouteContext(base)
        .withoutThreadTimelineContent()
        .copy(
            status = "no_permission",
            backgroundRefreshing = false,
            errorCode = code,
            errorServerMessage = serverMessage,
            errorTraceId = traceId?.takeIf { it.isNotBlank() },
            focusedMessageId = base.focusedMessageId,
            focusedMessageRequestNonce = base.focusedMessageRequestNonce,
            searchHitMark = base.searchHitMark,
        )

internal fun RaftThreadScreenPayload.asRefreshEmpty(base: RaftThreadScreenPayload): RaftThreadScreenPayload =
    withRouteContext(base).copy(
        status = "empty",
        backgroundRefreshing = false,
        errorCode = null,
        errorServerMessage = null,
        errorTraceId = null,
        messages = emptyList(),
        canLoadMoreBefore = false,
        canLoadMoreAfter = false,
        missedAfterSeq = null,
        olderMessagesStatus = "idle",
        newerMessagesStatus = "idle",
        emptyTitle = ThreadEmptyConversationTitle,
        emptyDetail = ThreadEmptyConversationDetail
    )

internal fun RaftThreadScreenPayload.asLoadedEmptyReplyThreadPayload(): RaftThreadScreenPayload =
    if (isLoadedEmptyReplyThread()) {
        copy(
            status = "empty",
            messages = emptyList(),
            canLoadMoreBefore = false,
            canLoadMoreAfter = false,
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            errorCode = null,
            errorTraceId = null,
            emptyTitle = ThreadReplyEmptyTitle,
            emptyDetail = ThreadReplyEmptyDetail
        )
    } else {
        this
    }

internal fun RaftThreadScreenPayload.isLoadedEmptyReplyThread(): Boolean =
    surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        messages.isEmpty() &&
        originStatus != "none" &&
        originStatus != "loading"

internal fun DataResult<*>.threadDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content"
        is DataResult.Empty -> "empty:${reason.name}"
        is DataResult.Error -> "error:${error.code}"
        is DataResult.NoPermission -> "no_permission:${blocker.code}"
    }

internal fun SharedThreadOriginResolution.focusedOriginDiagnosticsResult(): String =
    when (this) {
        is SharedThreadOriginResolution.Loaded -> "loaded"
        SharedThreadOriginResolution.Missing -> "missing"
        is SharedThreadOriginResolution.Error -> "error:$code"
    }

internal fun RaftThreadScreenPayload.acceptsFocusedOriginHydrationCompletion(
    parentChannelId: String,
    parentMessageId: String,
    originStatusAtStart: String,
    originMessageAtStart: RaftThreadMessageItem?
): Boolean =
    this.parentChannelId == parentChannelId &&
        (this.parentMessageId?.takeIf { it.isNotBlank() }
            ?: originParentMessageId.orEmpty()) == parentMessageId &&
        originStatus == originStatusAtStart &&
        originMessage == originMessageAtStart

internal fun RaftThreadScreenPayload.originDiagnostics(): String =
    "surface=$surfaceKind parentChannelId=${parentChannelId.orEmpty()} " +
        "parentMessageId=${parentMessageId.orEmpty()} originParentMessageId=${originParentMessageId.orEmpty()} " +
        "originStatus=$originStatus hasOriginMessage=${originMessage != null} " +
        "hasOriginPreview=${!originPreview.isNullOrBlank()}"

// task #326: the launch placeholder payload seeds emptyTitle with this literal; a resolved
// (non-loading) merge must not carry it forward into an empty/content frame, or the empty
// state shows "Loading..." forever.
internal const val ThreadRouteLoadingPlaceholderTitle = "Loading..."
internal const val ThreadEmptyConversationTitle = "No messages yet"
internal const val ThreadEmptyConversationDetail = "This conversation has no messages yet."

internal fun RaftThreadScreenPayload.mergedEmptyTitleWith(base: RaftThreadScreenPayload): String =
    if (
        base.emptyTitle == ThreadRouteLoadingPlaceholderTitle &&
            status in setOf("empty", "content")
    ) {
        emptyTitle
    } else {
        base.emptyTitle
    }

internal fun RaftThreadScreenPayload.mergedEmptyDetailWith(base: RaftThreadScreenPayload): String =
    if (
        base.emptyTitle == ThreadRouteLoadingPlaceholderTitle &&
            status in setOf("empty", "content")
    ) {
        emptyDetail
    } else {
        base.emptyDetail
    }

/**
 * Web `isFinalNotFound` without `history_limited` (botiverse/slock #16398, bug #555): a focused
 * message's context load returned a final not-found (`404` / `message_not_found`, not a transient
 * network error and not a plan history-window refusal). The thread falls back quietly to its latest
 * messages / replies and clears the stale focus target.
 */
internal fun isFinalFocusedMessageNotFoundError(error: build.raft.app.data.ScreenError): Boolean {
    if (error.historyLimitedTarget != null) return false
    val serverCode = error.serverCode?.trim()?.lowercase()
    if (serverCode == "history_limited") return false
    val code = error.code.trim().lowercase()
    return code == "http_404" ||
        code.endsWith("_http_404") ||
        code == "message_not_found" ||
        code == "message_id_invalid" ||
        code == "channel_id_invalid" ||
        serverCode == "message_not_found" ||
        serverCode == "message_id_invalid" ||
        serverCode == "channel_id_invalid"
}

internal fun RaftThreadScreenPayload.withRouteContext(base: RaftThreadScreenPayload): RaftThreadScreenPayload =
    (if (hasResolvedReplyThreadStreamFrom(base)) {
        copy(
            navigationLabel = base.navigationLabel,
            selectedTab = base.selectedTab,
            showModeTabs = base.showModeTabs,
            focusedMessageId = if (focusedTargetMissing) null else base.focusedMessageId,
            focusedMessageRequestNonce = if (focusedTargetMissing) 0 else base.focusedMessageRequestNonce,
            searchHitMark = if (focusedTargetMissing) null else base.searchHitMark,
            alignOwnMessagesRight = base.alignOwnMessagesRight,
            compactConsecutiveMessages = base.compactConsecutiveMessages,
            localOffsetMinutes = base.localOffsetMinutes,
            todayEpochDay = base.todayEpochDay ?: todayEpochDay,
            nowEpochMillis = base.nowEpochMillis ?: nowEpochMillis,
            timeFormat = base.timeFormat,
            knownMarkdownChannelNames =
                base.knownMarkdownChannelNames.ifEmpty { knownMarkdownChannelNames },
            knownMarkdownDirectMessagePeerNames =
                base.knownMarkdownDirectMessagePeerNames.ifEmpty { knownMarkdownDirectMessagePeerNames },
            emptyTitle = if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) emptyTitle else mergedEmptyTitleWith(base),
            emptyDetail = if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) emptyDetail else mergedEmptyDetailWith(base)
        )
    } else {
        copy(
            instanceId = base.instanceId.ifBlank { instanceId },
            sourceThreadId = base.sourceThreadId ?: sourceThreadId,
            navigationLabel = base.navigationLabel,
            selectedTab = base.selectedTab,
            showModeTabs = base.showModeTabs,
            focusedMessageId = if (focusedTargetMissing) null else base.focusedMessageId,
            focusedMessageRequestNonce = if (focusedTargetMissing) 0 else base.focusedMessageRequestNonce,
            searchHitMark = if (focusedTargetMissing) null else base.searchHitMark,
            alignOwnMessagesRight = base.alignOwnMessagesRight,
            compactConsecutiveMessages = base.compactConsecutiveMessages,
            localOffsetMinutes = base.localOffsetMinutes,
            todayEpochDay = base.todayEpochDay ?: todayEpochDay,
            nowEpochMillis = base.nowEpochMillis ?: nowEpochMillis,
            timeFormat = base.timeFormat,
            knownMarkdownChannelNames =
                base.knownMarkdownChannelNames.ifEmpty { knownMarkdownChannelNames },
            knownMarkdownDirectMessagePeerNames =
                base.knownMarkdownDirectMessagePeerNames.ifEmpty { knownMarkdownDirectMessagePeerNames },
            composer = base.composer.takeUnless { it.isDefaultThreadComposer() } ?: composer,
            // artin #111: a payload warmed without a route (Activity prewarm) takes the route's DM peer.
            dmPeerIdentity =
                dmPeerIdentity
                    ?: base.dmPeerIdentity.takeIf { surfaceKind == RaftThreadSurfaceKind.DirectMessage },
            emptyTitle = mergedEmptyTitleWith(base),
            emptyDetail = mergedEmptyDetailWith(base)
        )
    }).withReplyParentRouteIdentityFrom(base)

private fun RaftThreadScreenPayload.withReplyParentRouteIdentityFrom(
    routePayload: RaftThreadScreenPayload
): RaftThreadScreenPayload {
    if (
        surfaceKind != RaftThreadSurfaceKind.ReplyThread ||
        routePayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread
    ) {
        return this
    }
    val routeParentChannelId = routePayload.parentChannelId?.takeIf { it.isNotBlank() } ?: return this
    val routeParentMessageId =
        routePayload.parentMessageId?.takeIf { it.isNotBlank() }
            ?: routePayload.originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return this
    val currentParentChannelId = parentChannelId?.takeIf { it.isNotBlank() }
    val currentParentMessageId =
        parentMessageId?.takeIf { it.isNotBlank() }
            ?: originParentMessageId?.takeIf { it.isNotBlank() }
    if (
        (currentParentChannelId != null && currentParentChannelId != routeParentChannelId) ||
        (currentParentMessageId != null && currentParentMessageId != routeParentMessageId)
    ) {
        return this
    }
    return copy(
        parentChannelId = routeParentChannelId,
        parentMessageId = routeParentMessageId,
        originParentMessageId = originParentMessageId?.takeIf { it.isNotBlank() } ?: routeParentMessageId,
        parentSurfaceKind =
            routePayload.parentSurfaceKind?.takeIf { it.isNotBlank() }
                ?: parentSurfaceKind,
        parentChannelKind =
            routePayload.parentChannelKind?.takeIf { it.isNotBlank() }
                ?: parentChannelKind
    )
}

internal fun RaftThreadScreenPayload.withStoreResolvedReplyOriginFrom(
    storePayload: RaftThreadScreenPayload
): RaftThreadScreenPayload {
    if (
        surfaceKind != RaftThreadSurfaceKind.ReplyThread ||
        storePayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread ||
        originMessage != null ||
        storePayload.originStatus != "loaded"
    ) {
        return this
    }
    val storeOrigin = storePayload.originMessage ?: return this
    val currentParentChannelId = parentChannelId?.takeIf { it.isNotBlank() } ?: return this
    val storeParentChannelId = storePayload.parentChannelId?.takeIf { it.isNotBlank() } ?: return this
    val currentParentMessageId =
        parentMessageId?.takeIf { it.isNotBlank() }
            ?: originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return this
    val storeParentMessageId =
        storePayload.parentMessageId?.takeIf { it.isNotBlank() }
            ?: storePayload.originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return this
    if (
        currentParentChannelId != storeParentChannelId ||
        currentParentMessageId != storeParentMessageId ||
        storeOrigin.id != storeParentMessageId
    ) {
        return this
    }
    return copy(
        originMessage = storeOrigin,
        originPreview = storePayload.originPreview,
        originParentMessageId = storeParentMessageId,
        originStatus = "loaded",
        originErrorCode = null
    )
}

internal fun RaftThreadScreenPayload.withRouteIntentFrom(routePayload: RaftThreadScreenPayload): RaftThreadScreenPayload {
    val resolvedIdentityPayload =
        if (routePayload.resolveThreadRouteIdentity().canRenderTimelineCandidates) {
            withResolvedReplyThreadRouteIntentFrom(routePayload)
        } else {
            this
        }
    return resolvedIdentityPayload.copy(
        navigationLabel = routePayload.navigationLabel,
        selectedTab = routePayload.selectedTab,
        showModeTabs = routePayload.showModeTabs,
        focusedMessageId = routePayload.focusedMessageId,
        focusedMessageRequestNonce = routePayload.focusedMessageRequestNonce,
        searchHitMark = routePayload.searchHitMark,
        alignOwnMessagesRight = routePayload.alignOwnMessagesRight,
        compactConsecutiveMessages = routePayload.compactConsecutiveMessages,
        localOffsetMinutes = routePayload.localOffsetMinutes,
        todayEpochDay = routePayload.todayEpochDay ?: todayEpochDay,
        nowEpochMillis = routePayload.nowEpochMillis ?: nowEpochMillis,
        timeFormat = routePayload.timeFormat,
        knownMarkdownChannelNames =
            routePayload.knownMarkdownChannelNames.ifEmpty { knownMarkdownChannelNames },
        knownMarkdownDirectMessagePeerNames =
            routePayload.knownMarkdownDirectMessagePeerNames.ifEmpty { knownMarkdownDirectMessagePeerNames },
        composer =
            composer.copy(
                syncNonce = maxOf(composer.syncNonce, routePayload.composer.syncNonce),
                focusRequestNonce = maxOf(composer.focusRequestNonce, routePayload.composer.focusRequestNonce),
                focusRequestMeta =
                    if (routePayload.composer.focusRequestNonce > composer.focusRequestNonce) {
                        routePayload.composer.focusRequestMeta
                    } else {
                        composer.focusRequestMeta
                    },
            )
    )
}

internal fun RaftThreadScreenPayload.withHomeContextProjectionFrom(
    patch: RaftThreadScreenPayload
): RaftThreadScreenPayload {
    val knownNames =
        patch.knownMarkdownChannelNames.takeIf { it.isNotEmpty() && it != knownMarkdownChannelNames }
            ?: knownMarkdownChannelNames
    // Access is resolved exactly once by launchInitialAccessResolution and is
    // emitted atomically with ThreadAccessResolution.Resolved. Background Home
    // enrichment must never flip an already-mounted Composer into Join later.
    return copy(
        knownMarkdownChannelNames = knownNames,
        knownMarkdownDirectMessagePeerNames =
            patch.knownMarkdownDirectMessagePeerNames.ifEmpty { knownMarkdownDirectMessagePeerNames }
    )
}

private fun RaftThreadScreenPayload.withResolvedReplyThreadRouteIntentFrom(
    routePayload: RaftThreadScreenPayload
): RaftThreadScreenPayload =
    if (routePayload.hasResolvedReplyThreadStreamFrom(this)) {
        copy(
            sourceThreadId = routePayload.sourceThreadId,
            streamChannelId = routePayload.streamChannelId,
            parentChannelId = routePayload.parentChannelId,
            parentMessageId = routePayload.parentMessageId,
            composer =
                composer.copy(
                    streamChannelId =
                        routePayload.composer.streamChannelId?.takeIf { it.isNotBlank() }
                            ?: routePayload.streamChannelId?.takeIf { it.isNotBlank() }
                            ?: routePayload.sourceThreadId?.takeIf { it.isNotBlank() }
                )
        )
    } else {
        this
    }

internal fun buildMarkdownChannelLaunchPayload(
    currentPayload: RaftThreadScreenPayload,
    home: HomeSnapshot,
    channelLabel: String,
    requiredKind: ConversationKind? = null,
    knownMemberProfilesById: Map<String, MemberProfile> = emptyMap(),
    anchorMessageId: String? = null,
    authorityServerSlug: String? = null,
    actionId: String? = null,
    resolvedChannel: ConversationSummary? = null,
): RaftThreadScreenPayload? {
    val channel =
        resolvedChannel ?: resolveMarkdownChannelConversation(
            home = home,
            channelLabel = channelLabel,
            requiredKind = requiredKind,
            knownMemberProfilesById = knownMemberProfilesById,
            currentPayload = currentPayload,
            authorityServerSlug = authorityServerSlug,
            actionId = actionId,
        ) ?: return null
    val conversation = channel.toThreadLaunchConversationIdentity()
    val streamChannelId = conversation.threadStreamChannelId() ?: return null
    return buildStandaloneConversationThreadLaunchPayload(
        conversation = conversation,
        timeContext = currentPayload.toRaftTimeContext(),
        anchorMessageId = anchorMessageId,
        alignOwnMessagesRight = currentPayload.alignOwnMessagesRight,
        compactConsecutiveMessages = currentPayload.compactConsecutiveMessages,
        instanceIdOverride = "shared-shell-thread-$streamChannelId"
    )?.toInitialPayloadOrNull("shared-shell-thread-$streamChannelId")
}

internal fun buildMarkdownThreadRefLaunchPayload(
    currentPayload: RaftThreadScreenPayload,
    home: HomeSnapshot,
    channelLabel: String,
    threadShortId: String,
    parentMessageId: String,
    focusedMessageId: String? = null,
    threadChannelId: String? = null,
    requiredParentKind: ConversationKind? = null,
    knownMemberProfilesById: Map<String, MemberProfile> = emptyMap(),
    authorityServerSlug: String? = null,
    actionId: String? = null,
    resolvedChannel: ConversationSummary? = null,
): RaftThreadScreenPayload? {
    val channel =
        resolvedChannel ?: resolveMarkdownChannelConversation(
            home = home,
            channelLabel = channelLabel,
            requiredKind = requiredParentKind,
            knownMemberProfilesById = knownMemberProfilesById,
            currentPayload = currentPayload,
            threadShortId = threadShortId,
            authorityServerSlug = authorityServerSlug,
            actionId = actionId,
        ) ?: return null
    val routeIdentity = channel.resolveThreadRouteIdentity()
    val parentChannelId =
        routeIdentity.timelineChannelId
            ?: channel.messageStreamChannelId().value.takeIf { it.isNotBlank() }
            ?: return null
    val cleanParentMessageId = parentMessageId.takeIf { it.isNotBlank() } ?: return null
    val cleanThreadChannelId = threadChannelId?.takeIf { it.isNotBlank() }
    val instanceId =
        cleanThreadChannelId?.let { "shared-shell-thread-$it" }
            ?: "shared-shell-thread-$parentChannelId-$threadShortId"
    val conversation =
        buildThreadLaunchConversationIdentity(
            kind = ConversationKind.Thread,
            channelId = cleanThreadChannelId?.let(::ChannelId) ?: ChannelId(parentChannelId),
            threadChannelId = cleanThreadChannelId?.let(::ChannelId),
            parentChannelId = ChannelId(parentChannelId),
            parentMessageId = MessageId(cleanParentMessageId),
            parentSurfaceKind = channel.kind.threadParentSurfaceKindOrNull(),
            parentChannelKind = channel.kind.threadChannelKindWireValue()
        )
    return buildStandaloneConversationThreadLaunchPayload(
        conversation = conversation,
        timeContext = currentPayload.toRaftTimeContext(),
        anchorMessageId = focusedMessageId?.takeIf { it.isNotBlank() },
        alignOwnMessagesRight = currentPayload.alignOwnMessagesRight,
        compactConsecutiveMessages = currentPayload.compactConsecutiveMessages,
        instanceIdOverride = instanceId
    )?.toInitialPayloadOrNull(instanceId)
}

/** The channel id tasks of [this] conversation carry (`TaskSummary.channelId`). */
internal fun ConversationSummary.markdownTaskRefChannelId(): ChannelId? =
    resolveThreadRouteIdentity().timelineChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId)
        ?: messageStreamChannelId().takeIf { it.value.isNotBlank() }

internal fun resolveMarkdownChannelConversation(
    home: HomeSnapshot,
    channelLabel: String,
    requiredKind: ConversationKind? = null,
    knownMemberProfilesById: Map<String, MemberProfile> = emptyMap(),
    currentPayload: RaftThreadScreenPayload? = null,
    threadShortId: String? = null,
    authorityServerSlug: String? = null,
    actionId: String? = null,
): ConversationSummary? {
    // `lounge:@agent` (slock #16279): the Lounge of the agent currently called so. A Lounge is a
    // channel, never a DM.
    raftLoungeConversationAgentName(channelLabel)?.let { agentName ->
        if (requiredKind != null) return null
        return resolveMarkdownLoungeConversation(home, agentName, knownMemberProfilesById, currentPayload)
    }
    val rawKey = channelLabel.markdownChannelLookupKey()
    if (rawKey.isBlank()) return null
    // DM refs may pin the peer kind (`dm:@skyzh~agent`). A bare name that a
    // human and an agent share opens the first matching DM, like Web
    // `findDmByPeer` (see the end of this function).
    val directMessagePeerRef =
        if (requiredKind == ConversationKind.DirectMessage) {
            parseRaftDirectMessagePeerRef(rawKey) ?: return null
        } else {
            null
        }
    val key = directMessagePeerRef?.peerName ?: rawKey
    val requiredPeerKind = directMessagePeerRef?.peerKind
    fun ConversationSummary.matchesRequiredPeerKind(): Boolean =
        requiredPeerKind == null || directMessagePeerType.parsedMemberKindOrNull() == requiredPeerKind

    if (requiredKind == ConversationKind.DirectMessage &&
        home.currentMember.matchesMarkdownChannelLabel(key) &&
        (requiredPeerKind == null || home.currentMember.kind == requiredPeerKind)
    ) {
        val currentDmChannelId = currentPayload?.let { payload ->
            when {
                payload.parentSurfaceKind == RaftThreadSurfaceKind.DirectMessage ||
                    payload.parentChannelKind == "dm" ||
                    payload.resolveThreadRouteIdentity().parentConversationKind == ConversationKind.DirectMessage -> {
                    payload.parentChannelId?.takeIf { it.isNotBlank() }
                }
                payload.surfaceKind == RaftThreadSurfaceKind.DirectMessage ||
                    payload.channelKind == "dm" ||
                    payload.dmPeerIdentity != null -> {
                    payload.resolveThreadRouteIdentity().timelineChannelId
                        ?: payload.streamChannelId?.takeIf { it.isNotBlank() }
                        ?: payload.sourceThreadId?.takeIf { it.isNotBlank() }
                }
                else -> null
            }
        }

        if (!currentDmChannelId.isNullOrBlank()) {
            val existing =
                home.directMessages
                    .map { it.toConversationSummary() }
                    .firstOrNull {
                        it.messageStreamChannelId().value == currentDmChannelId ||
                            it.channelId?.value == currentDmChannelId ||
                            it.threadId.value == currentDmChannelId
                    }
            if (existing != null) {
                return existing
            }
            return ConversationSummary(
                threadId = ThreadId(currentDmChannelId),
                channelId = ChannelId(currentDmChannelId),
                kind = ConversationKind.DirectMessage,
                name = currentPayload?.dmPeerName ?: currentPayload?.title.orEmpty(),
                presenceMemberId = currentPayload?.dmPeerIdentity?.memberId
            )
        }

        if (currentPayload != null && !threadShortId.isNullOrBlank()) {
            val referencingMessage =
                currentPayload.messages.firstOrNull { it.body.contains(threadShortId) }
                    ?: currentPayload.originMessage?.takeIf { it.body.contains(threadShortId) }
            if (referencingMessage != null) {
                val authorId = referencingMessage.authorId.trim()
                val authorHandle = referencingMessage.authorHandle.trim()
                val authorName = referencingMessage.authorName.trim()
                val matchByAuthor =
                    home.directMessages
                        .map { it.toConversationSummary() }
                        .filter { dm -> dm.matchesRequiredPeerKind() }
                        .firstOrNull { dm ->
                            (authorId.isNotBlank() && dm.presenceMemberId?.value == authorId) ||
                                dm.markdownDirectMessagePeerAliases(knownMemberProfilesById).any { alias ->
                                    val aliasKey = alias.markdownChannelLookupKey().lowercase()
                                    (authorHandle.isNotBlank() && aliasKey == authorHandle.markdownChannelLookupKey().lowercase()) ||
                                        (authorName.isNotBlank() && aliasKey == authorName.markdownChannelLookupKey().lowercase())
                                }
                        }
                if (matchByAuthor != null) {
                    return matchByAuthor
                }
            }
        }
    }

    val surfaceJoint =
        if (requiredKind != ConversationKind.DirectMessage) {
            home.findSurfaceJointChannel(
                currentPayload = currentPayload,
                channelLookupKey = key,
                requiredKind = requiredKind,
            )
        } else {
            null
        }

    if (requiredKind != ConversationKind.DirectMessage) {
        when (
            val authority =
                inferMarkdownRefAuthority(
                    home = home,
                    currentPayload = currentPayload,
                    channelKey = key,
                    threadShortId = threadShortId,
                    knownMemberProfilesById = knownMemberProfilesById,
                    explicitAuthorityServerSlug = authorityServerSlug,
                    actionId = actionId,
                )
        ) {
            is MarkdownRefAuthority.CrossServer -> {
                // slock #18644 (threadRefRouteForReader / findJointTaskRefChannel): a ref authored
                // on another server names that server's channel. Match an active joint copy where
                // that server names the channel so; else fall back to the joint surface this
                // message is on if the ref names it by any active server's name (slock #19387).
                // Never match a same-named non-joint local channel.
                return home.channels
                    .map { it.toConversationSummary() }
                    .filter { conversation ->
                        (requiredKind == null || conversation.kind == requiredKind) &&
                            conversation.matchesJointChannelPeerName(key, authority)
                    }
                    .distinctBy { it.messageStreamChannelId().value }
                    .singleOrNull()
                    ?: surfaceJoint
            }
            MarkdownRefAuthority.UnknownOnJointSurface -> {
                // #proj-mobile:#709 / #triage:#901: on a joint surface whose author origin is not
                // yet known (e.g. cold open before roster/directory hydrates, or unmatched message),
                // still resolve a ref naming the current joint channel itself (by its local name or
                // any active `jointServers[].channelName`). Fail closed for every other channel so
                // unrelated local or peer channels are never misrouted.
                return surfaceJoint
            }
            MarkdownRefAuthority.SameServer -> Unit
        }
    }

    val matches =
        (if (requiredKind == ConversationKind.DirectMessage) home.directMessages else home.channels)
            .map { it.toConversationSummary() }
            .filter { conversation ->
                (requiredKind == null || conversation.kind == requiredKind) &&
                    if (requiredKind == ConversationKind.DirectMessage) {
                        conversation.matchesRequiredPeerKind() &&
                            conversation.markdownDirectMessagePeerAliases(knownMemberProfilesById)
                                .any { alias -> alias.markdownChannelLookupKey() == key }
                    } else {
                        conversation.name.markdownChannelLookupKey() == key
                    }
            }
            .distinctBy { it.messageStreamChannelId().value }
    matches.singleOrNull()?.let { return it }
    // slock #19387: a same-server author on a joint surface writing another active server's name
    // for that same joint channel opens the reader's copy when no local channel bears that name.
    if (requiredKind != ConversationKind.DirectMessage && matches.isEmpty() && surfaceJoint != null) {
        return surfaceJoint
    }
    // Web `findDmByPeer` resolves a bare human/agent twin name to the first
    // matching DM in list order. Other alias collisions still fail closed.
    return if (directMessagePeerRef != null &&
        requiredPeerKind == null &&
        key in home.markdownDirectMessageTwinPeerKeys(knownMemberProfilesById)
    ) {
        matches.firstOrNull()
    } else {
        null
    }
}

private sealed interface MarkdownRefAuthority {
    data object SameServer : MarkdownRefAuthority

    data class CrossServer(
        val serverSlugs: Set<String>,
        val serverIds: Set<String>,
    ) : MarkdownRefAuthority

    data object UnknownOnJointSurface : MarkdownRefAuthority
}

internal fun HomeSnapshot.isJointMarkdownSurface(
    currentPayload: RaftThreadScreenPayload?,
): Boolean =
    currentPayload != null && (
        currentPayload.channelKind.equals("joint", ignoreCase = true) ||
            currentPayload.parentChannelKind.equals("joint", ignoreCase = true) ||
            surfaceJointChannelRow(currentPayload) != null
        )

private fun HomeSnapshot.surfaceJointChannelRow(
    currentPayload: RaftThreadScreenPayload?,
): HomeChannelRow? {
    if (currentPayload == null) return null
    val surfaceChannelId =
        currentPayload.parentChannelId?.takeIf { it.isNotBlank() }
            ?: currentPayload.streamChannelId?.takeIf { it.isNotBlank() }
            ?: currentPayload.sourceThreadId?.takeIf { it.isNotBlank() }
    val payloadJointChannelId = currentPayload.jointChannelId?.takeIf { it.isNotBlank() }
    return when {
        surfaceChannelId != null ->
            channels.firstOrNull { candidate ->
                candidate.kind == ConversationKind.Joint &&
                    (candidate.channelId.value == surfaceChannelId || candidate.threadId.value == surfaceChannelId)
            }
        payloadJointChannelId != null ->
            channels.firstOrNull { candidate ->
                candidate.kind == ConversationKind.Joint &&
                    candidate.jointChannelId == payloadJointChannelId
            }
        else -> null
    }
}

private fun HomeSnapshot.findSurfaceJointChannel(
    currentPayload: RaftThreadScreenPayload?,
    channelLookupKey: String,
    requiredKind: ConversationKind?,
): ConversationSummary? {
    val row = surfaceJointChannelRow(currentPayload) ?: return null
    if (requiredKind != null && row.kind != requiredKind) return null
    val summary = row.toConversationSummary()
    val matchesSelf =
        summary.name.markdownChannelLookupKey() == channelLookupKey ||
            summary.jointServers.any { server ->
                server.id in summary.activeJointServerIds &&
                    server.channelName?.markdownChannelLookupKey() == channelLookupKey
            }
    return summary.takeIf { matchesSelf }
}

private fun ConversationSummary.matchesJointChannelPeerName(
    channelLookupKey: String,
    authority: MarkdownRefAuthority.CrossServer,
): Boolean {
    if (kind != ConversationKind.Joint) return false
    return jointServers.any { server ->
        server.id in activeJointServerIds &&
            server.channelName?.markdownChannelLookupKey() == channelLookupKey &&
            (
                (authority.serverSlugs.isNotEmpty() && server.slug.trim().lowercase() in authority.serverSlugs) ||
                    (authority.serverIds.isNotEmpty() && server.id in authority.serverIds)
            )
    }
}

private fun inferMarkdownRefAuthority(
    home: HomeSnapshot,
    currentPayload: RaftThreadScreenPayload?,
    channelKey: String,
    threadShortId: String?,
    knownMemberProfilesById: Map<String, MemberProfile>,
    explicitAuthorityServerSlug: String?,
    actionId: String?,
): MarkdownRefAuthority {
    val currentServerId = home.server.id.value.trim()
    val currentServerSlug = home.server.slug?.trim()?.lowercase().orEmpty()
    val explicit = explicitAuthorityServerSlug?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (explicit != null) {
        return if (currentServerSlug.isNotEmpty() && explicit == currentServerSlug) {
            MarkdownRefAuthority.SameServer
        } else {
            MarkdownRefAuthority.CrossServer(serverSlugs = setOf(explicit), serverIds = emptySet())
        }
    }
    if (currentPayload == null) return MarkdownRefAuthority.SameServer
    if (!home.isJointMarkdownSurface(currentPayload)) return MarkdownRefAuthority.SameServer
    val allMessages = currentPayload.messages + listOfNotNull(currentPayload.originMessage)
    // Prefer the exact tapped message identified by `actionId`. At runtime, `RaftMarkdownBody`
    // prefixes inline tag IDs with `scope.toRaftMarkdownInlineContentIdPrefix()` (`"slock-$scope:..."`),
    // translated/bilingual renders keep the message's `renderIdentity` prefix while hashing the
    // translated body, and task handoff cards use `"slock-task-handoff-${message.id}:..."`.
    val cleanActionId = actionId?.trim()?.takeIf { it.isNotEmpty() }
    val tappedMessage =
        cleanActionId?.let { id ->
            allMessages.firstOrNull { message ->
                val scope = message.threadMarkdownRenderSignature().inlineContentScope
                val prefixedScope = scope.toRaftMarkdownInlineContentIdPrefix()
                val renderIdentity = message.threadMessageRenderIdentity()
                val prefixedRenderIdentity = renderIdentity.toRaftMarkdownInlineContentIdPrefix()
                val handoffPrefix = "task-handoff-${message.id}".toRaftMarkdownInlineContentIdPrefix()
                id == prefixedScope ||
                    id.startsWith("$prefixedScope:") ||
                    id.startsWith("$prefixedRenderIdentity:") ||
                    id.startsWith("$handoffPrefix:") ||
                    id == scope ||
                    id.startsWith("$scope:")
            }
        }
    val matchingMessages =
        if (tappedMessage != null) {
            listOf(tappedMessage)
        } else {
            val shortId = threadShortId?.trim()?.takeIf { it.isNotEmpty() }
            if (shortId != null) {
                allMessages.filter { it.body.containsMarkdownChannelRefToken(channelKey, shortId) }
                    .ifEmpty {
                        allMessages.filter {
                            it.body.containsMarkdownChannelRefToken(channelKey, shortId = null) &&
                                it.body.contains(shortId, ignoreCase = true)
                        }
                    }
            } else {
                allMessages.filter { it.body.containsMarkdownChannelRefToken(channelKey, shortId = null) }
            }
        }
    if (matchingMessages.isEmpty()) return MarkdownRefAuthority.UnknownOnJointSurface
    val remoteSlugs = linkedSetOf<String>()
    val remoteIds = linkedSetOf<String>()
    var sawLocal = false
    var sawUnknown = false
    for (message in matchingMessages) {
        when (
            val authorAuthority =
                message.authorMarkdownRefAuthority(
                    home = home,
                    currentPayload = currentPayload,
                    knownMemberProfilesById = knownMemberProfilesById,
                    currentServerId = currentServerId,
                    currentServerSlug = currentServerSlug,
                )
        ) {
            MarkdownRefAuthority.SameServer -> sawLocal = true
            is MarkdownRefAuthority.CrossServer -> {
                remoteSlugs += authorAuthority.serverSlugs
                remoteIds += authorAuthority.serverIds
            }
            MarkdownRefAuthority.UnknownOnJointSurface -> sawUnknown = true
        }
    }
    return when {
        sawLocal && remoteSlugs.isEmpty() && remoteIds.isEmpty() && !sawUnknown -> MarkdownRefAuthority.SameServer
        !sawLocal && !sawUnknown && (remoteSlugs.isNotEmpty() || remoteIds.isNotEmpty()) ->
            MarkdownRefAuthority.CrossServer(serverSlugs = remoteSlugs, serverIds = remoteIds)
        else -> MarkdownRefAuthority.UnknownOnJointSurface
    }
}

private fun RaftThreadMessageItem.authorMarkdownRefAuthority(
    home: HomeSnapshot,
    currentPayload: RaftThreadScreenPayload,
    knownMemberProfilesById: Map<String, MemberProfile>,
    currentServerId: String,
    currentServerSlug: String,
): MarkdownRefAuthority {
    if (isOwn || authorId == home.currentMember.id.value) return MarkdownRefAuthority.SameServer
    val cleanAuthorId = authorId.trim()
    if (cleanAuthorId.isEmpty()) return MarkdownRefAuthority.UnknownOnJointSurface
    val member =
        currentPayload.members.firstOrNull { it.id == cleanAuthorId }
            ?: currentPayload.memberCandidates.firstOrNull { it.id == cleanAuthorId }
    val profile = knownMemberProfilesById[cleanAuthorId]
    // Web `senderKnownOnCurrentServer` (MessageItem.tsx:2374-2379): a member who belongs to the
    // viewer's server (including dual-server joint members where `inViewerServer == true` or
    // `profile.servers` contains `currentServerId`) is authoritative for the viewer's server.
    val knownOnCurrentServer =
        member?.inViewerServer == true ||
            profile?.inViewerServer == true ||
            profile?.serverId?.value == currentServerId ||
            profile?.servers?.any { it.id.trim() == currentServerId } == true ||
            (member != null && member.originServers.isEmpty() && member.sourceServerId == currentServerId)
    if (knownOnCurrentServer) return MarkdownRefAuthority.SameServer
    val remoteSlugs = linkedSetOf<String>()
    val remoteIds = linkedSetOf<String>()
    member?.originServers.orEmpty().forEach { server ->
        val sid = server.id.trim()
        val slug = server.slug.trim().lowercase()
        if (sid.isNotEmpty() && sid != currentServerId) remoteIds += sid
        if (slug.isNotEmpty() && slug != currentServerSlug) remoteSlugs += slug
    }
    profile?.servers.orEmpty().forEach { server ->
        val sid = server.id.trim()
        val slug = server.slug.trim().lowercase()
        if (sid.isNotEmpty() && sid != currentServerId) remoteIds += sid
        if (slug.isNotEmpty() && slug != currentServerSlug) remoteSlugs += slug
    }
    profile?.serverSlug?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != currentServerSlug }?.let { remoteSlugs += it }
    profile?.serverId?.value?.trim()?.takeIf { it.isNotEmpty() && it != currentServerId }?.let { remoteIds += it }
    member?.sourceServerId?.trim()?.takeIf { it.isNotEmpty() && it != currentServerId }?.let { remoteIds += it }
    return if (remoteSlugs.isNotEmpty() || remoteIds.isNotEmpty()) {
        MarkdownRefAuthority.CrossServer(serverSlugs = remoteSlugs, serverIds = remoteIds)
    } else {
        MarkdownRefAuthority.UnknownOnJointSurface
    }
}

/**
 * Boundary-checked match for `#<channelKey>` (optionally `:<shortId>`) inside a message body so a
 * prefix like `#anton-x-raft` never matches a longer channel name like `#anton-x-raft-local`.
 */
private fun String.containsMarkdownChannelRefToken(channelKey: String, shortId: String?): Boolean {
    val needle = if (shortId != null) "#$channelKey:$shortId" else "#$channelKey"
    var startIndex = 0
    while (startIndex <= length - needle.length) {
        val found = indexOf(needle, startIndex = startIndex, ignoreCase = true)
        if (found < 0) return false
        val endIndex = found + needle.length
        val after = getOrNull(endIndex)
        val validBoundary =
            if (shortId != null) {
                after == null || !after.isLetterOrDigit()
            } else {
                after == null || (!after.isLetterOrDigit() && after != '-' && after != '_')
            }
        if (validBoundary) return true
        startIndex = found + 1
    }
    return false
}

/**
 * The Lounge `lounge:@<agentName>` names, as a conversation this client can open: the agent is the one
 * the page's directory names so ([toMarkdownLoungeRefAgents], else the server directory's agents),
 * by the server's rule ([resolveRaftLoungeRefAgent]); its Lounge is the one this client knows (opened,
 * loaded, or carried on the agent's DM row). Null when either is unknown: a ref's open makes the
 * Lounge known first (`prepareMarkdownRefLounge`).
 */
internal fun resolveMarkdownLoungeConversation(
    home: HomeSnapshot,
    agentName: String,
    knownMemberProfilesById: Map<String, MemberProfile> = emptyMap(),
    currentPayload: RaftThreadScreenPayload? = null
): ConversationSummary? {
    val serverId = home.server.id.value
    val payloadAgents = currentPayload?.toMarkdownLoungeRefAgents().orEmpty()
    val directoryAgents = knownMemberProfilesById.values.markdownLoungeRefAgents(serverId)
    val agents =
        when {
            directoryAgents.isEmpty() -> payloadAgents
            payloadAgents.isEmpty() -> directoryAgents
            else -> (payloadAgents + directoryAgents).distinctBy { it.id }
        }
    val agent = resolveRaftLoungeRefAgent(agentName, agents) ?: return null
    val channelId =
        RaftAgentLounges.loungeOfAgent(serverId, agent.id)?.channelId?.value
            ?: home.directMessages.firstOrNull { it.presenceMemberId?.value == agent.id }?.lounge?.channelId?.value
            ?: return null
    return home.agentLoungeConversationRow(channelId)?.toConversationSummary()
}

/** This server's live agents among [this] directory profiles, as a `lounge:@agent` ref may name them. */
private fun Iterable<MemberProfile>.markdownLoungeRefAgents(serverId: String): List<RaftLoungeRefAgent> =
    filter { profile ->
        profile.kind == MemberKind.Agent &&
            profile.agentDeletedAt.isNullOrBlank() &&
            (profile.inViewerServer ?: (profile.serverId?.value?.let { it == serverId } ?: true))
    }.mapNotNull { profile ->
        val name = profile.handle.trim().removePrefix("@").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        RaftLoungeRefAgent(id = profile.id.value, name = name, displayName = profile.displayName.trim().takeIf { it.isNotEmpty() })
    }.distinctBy { it.id }

internal fun MemberProfile.matchesMarkdownChannelLabel(label: String): Boolean {
    val key = label.markdownChannelLookupKey().lowercase()
    if (key.isBlank()) return false
    return listOfNotNull(handle, displayName, id.value).any { candidate ->
        candidate.markdownChannelLookupKey().lowercase() == key
    }
}

private fun ConversationSummary.markdownDirectMessagePeerAliases(
    knownMemberProfilesById: Map<String, MemberProfile>
): List<String> {
    val profile =
        presenceMemberId
            ?.value
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let(knownMemberProfilesById::get)
    return listOfNotNull(name, profile?.handle, profile?.displayName)
        .mapNotNull { alias -> alias.trim().removePrefix("@").takeIf { it.isNotBlank() } }
        .distinctBy { it.lowercase() }
}

/**
 * DM peer names a markdown `dm:@peer[:short]` ref may resolve to. Each DM
 * contributes its bare aliases plus kind-pinned `alias~agent` / `alias~human`
 * forms. A bare name that a human and an agent share stays linkable and opens
 * the first matching DM (Web `findDmByPeer`); any other bare alias that maps
 * to more than one DM is left out so the ref stays plain text.
 */
/**
 * The channel names a body's `#name` refs become chips for (web: a channel the reader cannot
 * resolve stays text). Active peer names (`jointServers[].channelName`, slock #18644) are only
 * added on a joint conversation surface, scoped to the active peer servers connected to that
 * surface when known, so non-joint conversations and unrelated joint channels never chip them.
 */
internal fun HomeSnapshot.knownMarkdownChannelNames(
    currentPayload: RaftThreadScreenPayload? = null,
): List<String> {
    val surfaceJointRow = surfaceJointChannelRow(currentPayload)
    val isJointSurface = isJointMarkdownSurface(currentPayload)
    val surfacePeerServerIds: Set<String>? =
        surfaceJointRow?.activeJointServerIds?.filterTo(mutableSetOf()) { it != server.id.value }
    return buildList {
        channels.forEach { conversation ->
            conversation.name.trim().takeIf { it.isNotBlank() }?.let(::add)
            if (isJointSurface && conversation.kind == ConversationKind.Joint) {
                conversation.jointServers.forEach { jointServer ->
                    val activePeer =
                        jointServer.id in conversation.activeJointServerIds &&
                            jointServer.id != server.id.value
                    val matchesSurfacePeer =
                        surfacePeerServerIds == null || jointServer.id in surfacePeerServerIds
                    if (activePeer && matchesSurfacePeer) {
                        jointServer.channelName?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
        }
    }.distinctBy { it.lowercase() }
}

internal fun HomeSnapshot.knownMarkdownDirectMessagePeerNames(
    knownMemberProfilesById: Map<String, MemberProfile>
): List<String> {
    val twinKeys = markdownDirectMessageTwinPeerKeys(knownMemberProfilesById)
    val aliasesByLookupKey = linkedMapOf<String, MutableList<Pair<String, String>>>()
    directMessages.forEach { row ->
        val conversation = row.toConversationSummary()
        val conversationId = conversation.messageStreamChannelId().value.trim()
        if (conversationId.isBlank()) return@forEach
        val peerKind = conversation.directMessagePeerType.parsedMemberKindOrNull()
        conversation.markdownDirectMessagePeerAliases(knownMemberProfilesById).forEach { alias ->
            val key = alias.markdownChannelLookupKey()
            if (key.isBlank()) return@forEach
            aliasesByLookupKey.getOrPut(key) { mutableListOf() } += conversationId to alias
            if (peerKind == MemberKind.Agent || peerKind == MemberKind.Human) {
                val kindedAlias = formatRaftDirectMessagePeerRef(alias, peerKind)
                aliasesByLookupKey.getOrPut(kindedAlias.lowercase()) { mutableListOf() } += conversationId to kindedAlias
            }
        }
    }
    return aliasesByLookupKey.mapNotNull { (key, matches) ->
        matches.firstOrNull()?.second?.takeIf {
            key in twinKeys || matches.map { match -> match.first }.distinct().size == 1
        }
    }
}

/**
 * Lower-cased names held by both a human and an agent in this server. A bare
 * `dm:@name` ref to one of them opens the first matching DM (Web parity);
 * `~agent` / `~human` pins the side.
 */
internal fun HomeSnapshot.markdownDirectMessageTwinPeerKeys(
    knownMemberProfilesById: Map<String, MemberProfile>
): Set<String> {
    val kindsByKey = mutableMapOf<String, MutableSet<MemberKind>>()
    fun record(name: String?, kind: MemberKind?) {
        if (kind != MemberKind.Human && kind != MemberKind.Agent) return
        val key = name?.markdownChannelLookupKey().orEmpty()
        if (key.isNotBlank()) kindsByKey.getOrPut(key) { mutableSetOf() } += kind
    }
    knownMemberProfilesById.values.forEach { profile -> record(profile.handle, profile.kind) }
    record(currentMember.handle, currentMember.kind)
    directMessages.forEach { row ->
        val conversation = row.toConversationSummary()
        val peerKind = conversation.directMessagePeerType.parsedMemberKindOrNull()
        val profile = conversation.presenceMemberId?.value?.trim()?.let(knownMemberProfilesById::get)
        record(profile?.handle, peerKind)
        record(conversation.name, peerKind)
    }
    return kindsByKey.filterValues { it.size > 1 }.keys
}

private fun String.markdownChannelLookupKey(): String =
    trim()
        .let { value ->
            when {
                value.startsWith("dm:@", ignoreCase = true) -> value.drop(4)
                value.startsWith("#") -> value.drop(1)
                else -> value
            }
        }
        .substringBefore(":")
        .trim()
        .lowercase()

private fun RaftThreadScreenPayload.markdownThreadRefTarget(
    parentChannelId: String,
    threadShortId: String
): MarkdownThreadRefTarget? = markdownThreadRefCandidates(parentChannelId, threadShortId).singleMarkdownThreadRefTarget()

/** Every message of this payload's [parentChannelId] timeline (and its origin) whose id starts with [threadShortId]. */
internal fun RaftThreadScreenPayload.markdownThreadRefCandidates(
    parentChannelId: String,
    threadShortId: String
): List<MarkdownThreadRefTarget> {
    val shortId = threadShortId.trim().lowercase()
    if (parentChannelId.isBlank() || shortId.isBlank()) return emptyList()
    val routeIsParentChannel =
        surfaceKind != RaftThreadSurfaceKind.ReplyThread &&
            (sourceThreadId == parentChannelId || streamChannelId == parentChannelId)
    val originIsParentMessage =
        this.parentChannelId == parentChannelId &&
            originMessage != null
    val candidateMessages =
        (if (routeIsParentChannel) messages else emptyList()) +
            if (originIsParentMessage) listOfNotNull(originMessage) else emptyList()
    return candidateMessages
        .filter { message -> message.id.lowercase().startsWith(shortId) }
        .map { message ->
            MarkdownThreadRefTarget(
                parentMessageId = message.id,
                threadChannelId = message.threadChannelId
            )
        }
}

/**
 * The one target these candidates name, merged across sources (a source that knows the thread
 * fills in one that does not). Null when there is none or when two different messages match.
 */
internal fun List<MarkdownThreadRefTarget>.singleMarkdownThreadRefTarget(): MarkdownThreadRefTarget? {
    val byMessage = groupBy { it.parentMessageId }
    val matches = byMessage.values.singleOrNull() ?: return null
    return MarkdownThreadRefTarget(
        parentMessageId = matches.first().parentMessageId,
        focusedMessageId = matches.firstNotNullOfOrNull { it.focusedMessageId?.takeIf(String::isNotBlank) },
        threadChannelId = matches.firstNotNullOfOrNull { it.threadChannelId?.takeIf(String::isNotBlank) }
    )
}

internal fun ThreadSnapshot.markdownThreadRefTarget(
    parentChannelId: String,
    threadShortId: String
): MarkdownThreadRefTarget? {
    val expectedShortId = threadShortId.trim().lowercase()
    val routeThread = conversation.thread
    if (
        conversation.kind == ConversationKind.Thread &&
        routeThread != null &&
        routeThread.parentChannelId.value == parentChannelId &&
        routeThread.parentMessageId.value.isNotBlank()
    ) {
        return MarkdownThreadRefTarget(
            parentMessageId = routeThread.parentMessageId.value,
            focusedMessageId =
                highlightedMessageId
                    ?.value
                    ?.takeIf { it.isNotBlank() && it != routeThread.parentMessageId.value },
            threadChannelId = routeThread.streamChannelId?.value
        )
    }
    val targetMessageId =
        highlightedMessageId
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: parentMessage
                ?.id
                ?.value
                ?.takeIf { it.isNotBlank() }
            ?: messages
                .firstOrNull { message ->
                    message.channelId?.value == parentChannelId &&
                        message.id.value.lowercase().startsWith(expectedShortId)
                }
                ?.id
                ?.value
    return targetMessageId?.let { MarkdownThreadRefTarget(parentMessageId = it) }
}

internal fun RaftThreadScreenPayload.withoutRouteCandidateContent(): RaftThreadScreenPayload =
    if (!resolveThreadRouteIdentity().canRenderTimelineCandidates) {
        val originCandidate = validatedUnresolvedReplyOriginCandidate()
        copy(
            status = if (hasRenderableThreadContent() && status != "error") "loading" else status,
            backgroundRefreshing = false,
            messages = emptyList(),
            originMessage = originCandidate,
            originPreview = if (originCandidate != null) originPreview else null,
            originStatus = if (originCandidate != null) originStatus else "none",
            originErrorCode = null,
            tasks = emptyList(),
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            members = emptyList(),
            memberCandidates = emptyList(),
            settingsActions = emptyList()
        )
    } else {
        copy(
            status = "loading",
            backgroundRefreshing = false,
            messages = emptyList(),
            originMessage = null,
            originPreview = null,
            originStatus = "none",
            originErrorCode = null,
            tasks = emptyList(),
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            errorCode = null,
            showComposer = true,
            joined = true,
            canSend = true,
            membersCount = 0,
            members = emptyList(),
            memberCandidates = emptyList(),
            settingsActions = emptyList()
        ).withLaunchHeaderContext()
    }

private fun RaftThreadScreenPayload.validatedUnresolvedReplyOriginCandidate(): RaftThreadMessageItem? {
    val expectedParentMessageId =
        parentMessageId?.takeIf { it.isNotBlank() }
            ?: originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return null
    if (surfaceKind != RaftThreadSurfaceKind.ReplyThread) return null
    if (sourceThreadId?.isNotBlank() == true || streamChannelId?.isNotBlank() == true) return null
    return originMessage?.takeIf { message -> message.id == expectedParentMessageId }
}

internal fun RaftThreadScreenPayload.needsReplyThreadStreamResolution(): Boolean {
    val parentChannel = parentChannelId?.takeIf { it.isNotBlank() } ?: return false
    val parentMessage = parentMessageId?.takeIf { it.isNotBlank() }
        ?: originParentMessageId?.takeIf { it.isNotBlank() }
        ?: return false
    val streamCandidate =
        streamChannelId?.takeIf { it.isNotBlank() }
            ?: sourceThreadId?.takeIf { it.isNotBlank() }
    return surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        parentMessage.isNotBlank() &&
        (streamCandidate == null || streamCandidate == parentChannel)
}

internal fun RaftThreadScreenPayload.shouldFetchReplyThreadByParentPair(): Boolean =
    surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        parentChannelId?.isNotBlank() == true &&
        (parentMessageId?.isNotBlank() == true || originParentMessageId?.isNotBlank() == true)

private fun RaftThreadScreenPayload.shouldResolveReplyThreadByParentPair(): Boolean =
    shouldFetchReplyThreadByParentPair() &&
        needsReplyThreadStreamResolution()

internal fun RaftThreadScreenPayload.hasUntrustedReplyThreadStreamHint(): Boolean {
    val parentChannel = parentChannelId?.takeIf { it.isNotBlank() } ?: return false
    parentMessageId?.takeIf { it.isNotBlank() }
        ?: originParentMessageId?.takeIf { it.isNotBlank() }
        ?: return false
    val streamCandidate =
        streamChannelId?.takeIf { it.isNotBlank() }
            ?: sourceThreadId?.takeIf { it.isNotBlank() }
            ?: return false
    return surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        streamCandidate != parentChannel
}

internal fun ThreadSnapshot.parentPairMatchesRoute(base: RaftThreadScreenPayload): Boolean {
    val expectedParentChannelId = base.parentChannelId?.takeIf { it.isNotBlank() } ?: return true
    val expectedParentMessageId =
        base.parentMessageId?.takeIf { it.isNotBlank() }
            ?: base.originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return true
    val thread = conversation.thread
    if (thread != null) {
        return thread.parentChannelId.value == expectedParentChannelId &&
            thread.parentMessageId.value == expectedParentMessageId
    }
    val parent = parentMessage ?: return true
    return parent.channelId?.value == expectedParentChannelId &&
        parent.id.value == expectedParentMessageId
}

internal fun RaftThreadScreenPayload.hasResolvedReplyThreadStreamFrom(base: RaftThreadScreenPayload): Boolean {
    val source = sourceThreadId?.takeIf { it.isNotBlank() } ?: return false
    val baseSource =
        base.streamChannelId?.takeIf { it.isNotBlank() }
            ?: base.sourceThreadId?.takeIf { it.isNotBlank() }
            ?: base.parentChannelId?.takeIf { it.isNotBlank() }
            ?: return false
    return surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        base.surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        source != baseSource
}

internal fun RaftThreadScreenPayload.withResolvedReplyThreadAction(
    action: ThreadActionResult
): RaftThreadScreenPayload {
    val threadChannelId = action.threadChannelId.value.takeIf { it.isNotBlank() } ?: return this
    val resolvedParentMessageId =
        action.parentMessageId?.value?.takeIf { it.isNotBlank() }
            ?: parentMessageId
            ?: originParentMessageId
    return copy(
        instanceId = "shared-shell-thread-$threadChannelId",
        sourceThreadId = threadChannelId,
        streamChannelId = threadChannelId,
        parentMessageId = resolvedParentMessageId,
        originParentMessageId = resolvedParentMessageId ?: originParentMessageId,
        originMessage =
            originMessage?.copy(
                threadChannelId = threadChannelId,
                replyCount = maxOf(originMessage.replyCount, action.replyCount)
            ),
        composer =
            composer.copy(
                parentMessageId = resolvedParentMessageId ?: composer.parentMessageId,
                streamChannelId = threadChannelId
            )
    )
}
