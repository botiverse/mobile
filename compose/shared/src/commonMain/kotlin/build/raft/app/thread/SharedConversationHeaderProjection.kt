package build.raft.app.thread

import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftChannelKindGlyph
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.accepts
import build.raft.app.areCompatibleRegularChannelKinds
import build.raft.app.canRetainThreadPageFor
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelPendingPatchOverlay
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.get
import build.raft.app.messages
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.MemberKind
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.parsedThreadParentSurfaceKindOrNull
import build.raft.app.raftChannelKindGlyph
import build.raft.app.raftChannelRecordKindGlyph
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.accepts
import build.raft.app.thread.resolveThreadRouteIdentity

internal data class ConversationAccessCandidate(
    val ids: Set<String>,
    val conversationKind: ConversationKind,
    val surfaceKind: String,
    val joined: Boolean,
    val archived: Boolean,
    val permissions: ConversationPermissions
)

internal data class ThreadHeaderDisplayModel(
    val title: String,
    val subtitle: String?,
    val surfaceKind: String,
    val channelKind: String,
    val dmPeerAvatarWireValue: String? = null,
    val dmPeerAvatarLabel: String = title.take(2).uppercase(),
    val dmPeerIdentity: MemberDetailIdentity? = null,
    /**
     * Reply threads only: the peer of the parent DM, from the accepted parent directory row.
     * A thread in the DM with a removed App Bot is read-only like the DM (botiverse/slock #11321).
     */
    val replyParentDmPeerIdentity: MemberDetailIdentity? = null,
    // task #396 / slock #17858: Channel-surface only; a bridged channel's header draws its provider's glyph.
    val bridgeProvider: String? = null,
    /** Channel-surface only: a bridged channel's stopped sync, the warning Badge after its name. */
    val bridgeSyncProblem: RaftBridgeSyncProblem? = null,
    /** Channel-surface only: provider-specific tooltip reason for [bridgeSyncProblem]. */
    val bridgeSyncReason: RaftBridgeSyncReason? = null,
    /** Channel-surface only: the directory row's `guestVisible` / archived state. */
    val channelGuestVisible: Boolean = false,
    val channelArchived: Boolean = false,
    /** Channel-surface only: the directory row's `hasExternalRelation`. */
    val channelHasExternalRelation: Boolean = false,
    /**
     * The header's server `publicPageLive`, read from the session server list (never from the
     * route payload). Applied by the Thread route after projection.
     */
    val serverPublicPageLive: Boolean = false,
) {
    /** Web ChatPanel.tsx:1366: the channel header icon carries the public-page globe. */
    val channelOnPublicPage: Boolean
        get() =
            surfaceKind == RaftThreadSurfaceKind.Channel &&
                build.raft.app.components.channelOnPublicPage(
                    serverPublicPageLive = serverPublicPageLive,
                    channelKind = channelKind,
                    guestVisible = channelGuestVisible,
                    archived = channelArchived,
                )

    /** The channel header's glyph, from the one chooser (web ChatPanel `ChannelIcon`). */
    val channelKindGlyph: RaftChannelKindGlyph
        get() =
            if (surfaceKind == RaftThreadSurfaceKind.Channel) {
                raftChannelRecordKindGlyph(channelKind, channelOnPublicPage, channelHasExternalRelation, bridgeProvider)
            } else {
                // A reply thread's header is not the channel's: its type alone.
                raftChannelKindGlyph(channelKind, channelOnPublicPage)
            }
}

/**
 * Resolves the canonical non-DM channel ID whose metadata governs this route, or `null` for DMs,
 * DM reply threads, unresolvable-parent reply threads, and task conversations (which carry
 * `parentChannelId` for their host channel, not their own channel entity).
 */
internal fun RaftThreadScreenPayload.canonicalChannelEntityIdOrNull(): String? {
    if (isTaskConversationSurface()) return null
    return when (surfaceKind) {
        RaftThreadSurfaceKind.Channel ->
            resolveThreadRouteIdentity().timelineChannelId
                ?: joinChannelTargetId()?.value?.trim()?.takeIf { it.isNotEmpty() }
        RaftThreadSurfaceKind.ReplyThread ->
            if (parentSurfaceKind.parsedThreadParentSurfaceKindOrNull() == RaftThreadSurfaceKind.Channel) {
                parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        else -> null
    }
}

/**
 * Mirrors [acceptsConversationHeaderProjection] / [acceptsReplyThreadParentHeaderProjection] kind
 * compatibility: regular server channels (`channel` <-> `private`) toggle visibility in place,
 * untyped `"channel"` routes accept any canonical non-DM kind, and typed `"private"` / `"joint"`
 * routes reject cross-kind mismatches.
 */
internal fun RaftThreadScreenPayload.acceptsCanonicalChannelType(canonicalType: String): Boolean {
    val cleanCanonical = canonicalType.normalizedHeaderChannelKind() ?: return false
    val expectedKind =
        if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
            parentChannelKind.normalizedHeaderChannelKind()
        } else {
            resolveThreadRouteIdentity().channelKind.normalizedHeaderChannelKind()
                ?: channelKind.normalizedHeaderChannelKind()
        }
    if (expectedKind == null || expectedKind == RaftThreadSurfaceKind.Channel) return true
    return cleanCanonical == expectedKind || areCompatibleRegularChannelKinds(expectedKind, cleanCanonical)
}

/**
 * Overlays canonical channel metadata from `SharedChannelEntityStore` (or a pre-fetch pending
 * patch) onto a resolved [ThreadHeaderDisplayModel]. Both Compose `ThreadPageHeader` and iOS
 * native `UINavigationBar` (Frame-0 prefill + live bridge) consume this projection.
 *
 * Strictly a no-op for DMs, DM reply threads, unresolvable-parent reply threads, task
 * conversations, mismatched channel IDs, and incompatible channel kinds (`private` vs `joint`).
 */
internal fun ThreadHeaderDisplayModel.withCanonicalChannelEntity(
    routePayload: RaftThreadScreenPayload,
    entity: CanonicalChannelEntity?,
    pendingPatch: ChannelPendingPatchOverlay? = null,
): ThreadHeaderDisplayModel {
    if (entity == null && pendingPatch == null) return this
    if (surfaceKind == RaftThreadSurfaceKind.DirectMessage || routePayload.isTaskConversationSurface()) {
        return this
    }
    val expectedChannelId = routePayload.canonicalChannelEntityIdOrNull() ?: return this
    return when (surfaceKind) {
        RaftThreadSurfaceKind.Channel -> {
            if (entity != null) {
                if (entity.channelId.value.trim() != expectedChannelId) return this
                if (!routePayload.acceptsCanonicalChannelType(entity.channelType)) return this
                val safeTitle =
                    threadHeaderSafeTitleOrNull(entity.name, routePayload.conversationHeaderLookupIds().toSet())
                        ?.let { threadHeaderDisplayTitle(it, surfaceKind) }
                        ?: title
                val nextSubtitle = entity.description?.takeIf { it.isNotBlank() }
                if (
                    safeTitle == title &&
                    nextSubtitle == subtitle &&
                    entity.channelType == channelKind &&
                    entity.bridgeProvider == bridgeProvider &&
                    entity.bridgeSyncProblem == bridgeSyncProblem &&
                    entity.bridgeSyncReason == bridgeSyncReason &&
                    entity.visitorVisible == channelGuestVisible &&
                    entity.archived == channelArchived &&
                    entity.hasExternalRelation == channelHasExternalRelation
                ) {
                    this
                } else {
                    copy(
                        title = safeTitle,
                        subtitle = nextSubtitle,
                        channelKind = entity.channelType,
                        bridgeProvider = entity.bridgeProvider,
                        bridgeSyncProblem = entity.bridgeSyncProblem,
                        bridgeSyncReason = entity.bridgeSyncReason,
                        channelGuestVisible = entity.visitorVisible,
                        channelArchived = entity.archived,
                        channelHasExternalRelation = entity.hasExternalRelation,
                    )
                }
            } else {
                val pending = pendingPatch ?: return this
                val pendingType = pending.channelType
                if (pendingType != null && !routePayload.acceptsCanonicalChannelType(pendingType)) return this
                val nextTitle =
                    pending.name
                        ?.let { threadHeaderSafeTitleOrNull(it, routePayload.conversationHeaderLookupIds().toSet()) }
                        ?.let { threadHeaderDisplayTitle(it, surfaceKind) }
                        ?: title
                val nextSubtitle =
                    if (pending.updateDescription) {
                        pending.description?.takeIf { it.isNotBlank() }
                    } else {
                        subtitle
                    }
                val nextChannelKind = pendingType ?: channelKind
                val nextGuestVisible = pending.expectedVisitorVisibleFor(nextTitle) ?: channelGuestVisible
                val nextArchived = pending.archived ?: channelArchived
                if (
                    nextTitle == title &&
                    nextSubtitle == subtitle &&
                    nextChannelKind == channelKind &&
                    nextGuestVisible == channelGuestVisible &&
                    nextArchived == channelArchived
                ) {
                    this
                } else {
                    copy(
                        title = nextTitle,
                        subtitle = nextSubtitle,
                        channelKind = nextChannelKind,
                        channelGuestVisible = nextGuestVisible,
                        channelArchived = nextArchived,
                    )
                }
            }
        }
        RaftThreadSurfaceKind.ReplyThread -> {
            if (entity != null) {
                if (entity.channelId.value.trim() != expectedChannelId) return this
                if (!routePayload.acceptsCanonicalChannelType(entity.channelType)) return this
                val nextSubtitle = threadChannelHeaderSubtitle(entity.name) ?: subtitle
                val nextChannelKind = entity.channelType.normalizedHeaderChannelKind() ?: channelKind
                if (nextSubtitle == subtitle && nextChannelKind == channelKind) {
                    this
                } else {
                    copy(
                        subtitle = nextSubtitle,
                        channelKind = nextChannelKind,
                    )
                }
            } else {
                val pending = pendingPatch ?: return this
                val pendingType = pending.channelType
                if (pendingType != null && !routePayload.acceptsCanonicalChannelType(pendingType)) return this
                val nextSubtitle = pending.name?.let(::threadChannelHeaderSubtitle) ?: subtitle
                val nextChannelKind = pendingType?.normalizedHeaderChannelKind() ?: channelKind
                if (nextSubtitle == subtitle && nextChannelKind == channelKind) {
                    this
                } else {
                    copy(
                        subtitle = nextSubtitle,
                        channelKind = nextChannelKind,
                    )
                }
            }
        }
        else -> this
    }
}

internal sealed interface ThreadHeaderProjectionInput {
    // Order IS the contract (t432 family ③): implementations list ids that name the
    // conversation rendered by the header before related ids. For a reply thread that is
    // the exact parent Channel/DM, never the child stream projection.
    val lookupIds: List<String>
    val surfaceKind: String
    val dmPeerIdentity: MemberDetailIdentity?
        get() = null

    fun accepts(projection: SharedConversationDirectoryProjection): Boolean

    fun acceptsForDisplay(projection: SharedConversationDirectoryProjection): Boolean

    fun acceptsContentPayload(contentPayload: RaftThreadScreenPayload): Boolean

    fun displayModel(
        projection: SharedConversationDirectoryProjection?,
        contentPayload: RaftThreadScreenPayload
    ): ThreadHeaderDisplayModel
}

internal fun RaftThreadScreenPayload.threadHeaderProjectionInput(): ThreadHeaderProjectionInput =
    when (surfaceKind) {
        RaftThreadSurfaceKind.DirectMessage ->
            DirectMessageThreadHeaderProjectionInput(
                routePayload = this,
                lookupIds = conversationHeaderLookupIds()
            )
        RaftThreadSurfaceKind.Channel ->
            ChannelThreadHeaderProjectionInput(
                routePayload = this,
                lookupIds = conversationHeaderLookupIds()
            )
        else ->
            ReplyThreadHeaderProjectionInput(
                routePayload = this,
                lookupIds = conversationHeaderLookupIds()
            )
    }

internal fun RaftThreadScreenPayload.threadHeaderProjectionRoutePayload(): RaftThreadScreenPayload =
    copy(
        title = "",
        subtitle = null,
        status = "loading",
        messages = emptyList(),
        originMessage = null,
        originPreview = null,
        originStatus = "none",
        tasks = emptyList(),
        members = emptyList(),
        memberCandidates = emptyList(),
        dmPeerName = null,
        dmPeerAvatarUrl = null,
        dmPeerAvatarLabel = null
    )

internal fun ThreadHeaderProjectionInput.stableProjection(
    current: SharedConversationDirectoryProjection?,
    previous: SharedConversationDirectoryProjection?
): SharedConversationDirectoryProjection? =
    current?.takeIf(::acceptsForDisplay) ?: previous?.takeIf(::acceptsForDisplay)

internal fun ThreadHeaderProjectionInput.stableProjectionSource(
    current: SharedConversationDirectoryProjection?,
    previous: SharedConversationDirectoryProjection?
): String =
    when {
        current?.takeIf(::acceptsForDisplay) != null -> "current"
        previous?.takeIf(::acceptsForDisplay) != null -> "previous"
        else -> "fallback"
    }

internal fun ThreadHeaderProjectionInput.headerProjectionDiagnostics(): String =
    buildString {
        append("surface=").append(surfaceKind.headerDiagnosticValue())
        append(" lookupIds=").append(lookupIds.headerDiagnosticList())
    }

internal fun Map<String, SharedConversationDirectoryProjection>.headerProjectionMapDiagnostics(): String =
    buildString {
        append("count=").append(size)
        append(" keys=").append(keys.sorted().headerDiagnosticList())
        if (isNotEmpty()) {
            append(" entries=")
            append(
                entries
                    .sortedBy { it.key }
                    .take(6)
                    .joinToString(prefix = "[", postfix = "]") { (key, projection) ->
                        "${key.headerDiagnosticValue()}->${projection.headerProjectionDiagnostics()}"
                    }
            )
            if (size > 6) append("+").append(size - 6)
        }
    }

internal fun SharedConversationDirectoryProjection?.headerProjectionDiagnostics(): String =
    this?.let { projection ->
        buildString {
            append("{server=").append(projection.serverId.headerDiagnosticValue())
            append(" canonical=").append(projection.canonicalChannelId.headerDiagnosticValue())
            append(" aliases=").append(projection.aliases.sorted().headerDiagnosticList())
            append(" surface=").append(projection.surfaceKind.headerDiagnosticValue())
            append(" channelKind=").append(projection.channelKind.headerDiagnosticValue())
            append(" title=").append(projection.title.headerDiagnosticValue())
            append(" subtitle=").append(projection.subtitle.headerDiagnosticValue())
            append(" avatar=").append(projection.avatarWireValue.headerAvatarDiagnosticValue())
            append(" avatarLabel=").append(projection.avatarLabel.headerDiagnosticValue())
            append(" peerIdentity=").append(projection.peerIdentity.headerDiagnosticValue())
            append(" parentChannelId=").append(projection.parentChannelId.headerDiagnosticValue())
            append(" parentMessageId=").append(projection.parentMessageId.headerDiagnosticValue())
            append(" joined=").append(projection.joined)
            append(" archived=").append(projection.archived)
            append("}")
        }
    } ?: "null"

internal fun ThreadHeaderDisplayModel.headerDisplayDiagnostics(): String =
    buildString {
        append("{title=").append(title.headerDiagnosticValue())
        append(" subtitle=").append(subtitle.headerDiagnosticValue())
        append(" surface=").append(surfaceKind.headerDiagnosticValue())
        append(" channelKind=").append(channelKind.headerDiagnosticValue())
        append(" dmPeerAvatar=").append(dmPeerAvatarWireValue.headerAvatarDiagnosticValue())
        append(" dmPeerAvatarLabel=").append(dmPeerAvatarLabel.headerDiagnosticValue())
        append(" dmPeerIdentity=").append(dmPeerIdentity.headerDiagnosticValue())
        append("}")
    }

internal fun RaftThreadScreenPayload.headerRouteDiagnostics(): String =
    buildString {
        append("{instanceId=").append(instanceId.headerDiagnosticValue())
        append(" status=").append(status.headerDiagnosticValue())
        append(" surface=").append(surfaceKind.headerDiagnosticValue())
        append(" channelKind=").append(channelKind.headerDiagnosticValue())
        append(" sourceThreadId=").append(sourceThreadId.headerDiagnosticValue())
        append(" streamChannelId=").append(streamChannelId.headerDiagnosticValue())
        append(" parentChannelId=").append(parentChannelId.headerDiagnosticValue())
        append(" parentMessageId=").append(parentMessageId.headerDiagnosticValue())
        append(" parentSurface=").append(parentSurfaceKind.headerDiagnosticValue())
        append(" parentChannelKind=").append(parentChannelKind.headerDiagnosticValue())
        append(" dmPeerIdentity=").append(dmPeerIdentity.headerDiagnosticValue())
        append(" dmPeerName=").append(dmPeerName.headerDiagnosticValue())
        append(" dmPeerAvatar=").append(dmPeerAvatarUrl.headerAvatarDiagnosticValue())
        append(" dmPeerAvatarLabel=").append(dmPeerAvatarLabel.headerDiagnosticValue())
        append(" title=").append(title.headerDiagnosticValue())
        append(" subtitle=").append(subtitle.headerDiagnosticValue())
        append("}")
    }

private data class DirectMessageThreadHeaderProjectionInput(
    private val routePayload: RaftThreadScreenPayload,
    override val lookupIds: List<String>
) : ThreadHeaderProjectionInput {
    override val surfaceKind: String = RaftThreadSurfaceKind.DirectMessage
    override val dmPeerIdentity: MemberDetailIdentity?
        get() = routePayload.dmPeerIdentity

    override fun accepts(projection: SharedConversationDirectoryProjection): Boolean =
        routePayload.acceptsConversationHeaderProjection(projection)

    override fun acceptsForDisplay(projection: SharedConversationDirectoryProjection): Boolean =
        accepts(projection) &&
            threadHeaderSafeTitleOrNull(projection.title, routePayload.conversationHeaderIdentityIds()) != null

    override fun acceptsContentPayload(contentPayload: RaftThreadScreenPayload): Boolean =
        routePayload.acceptsDirectMessageHeaderContentPayload(contentPayload)

    override fun displayModel(
        projection: SharedConversationDirectoryProjection?,
        contentPayload: RaftThreadScreenPayload
    ): ThreadHeaderDisplayModel {
        val matchingContent = contentPayload.takeIf(::acceptsContentPayload)
        return projection?.takeIf(::acceptsForDisplay)
            ?.let { accepted ->
                routePayload.threadHeaderDisplayModelFromDirectory(
                    projection = accepted,
                    matchingContentPayload = matchingContent,
                )
            }
            ?: (matchingContent ?: routePayload).threadHeaderFallbackDisplayModel(
                fallbackDmPeerIdentity = routePayload.dmPeerIdentity,
            )
    }
}

private data class ChannelThreadHeaderProjectionInput(
    private val routePayload: RaftThreadScreenPayload,
    override val lookupIds: List<String>
) : ThreadHeaderProjectionInput {
    override val surfaceKind: String = RaftThreadSurfaceKind.Channel

    override fun accepts(projection: SharedConversationDirectoryProjection): Boolean =
        routePayload.acceptsConversationHeaderProjection(projection)

    override fun acceptsForDisplay(projection: SharedConversationDirectoryProjection): Boolean =
        accepts(projection) &&
            threadHeaderSafeTitleOrNull(projection.title, lookupIds.toSet()) != null

    override fun acceptsContentPayload(contentPayload: RaftThreadScreenPayload): Boolean =
        routePayload.acceptsChannelHeaderContentPayload(contentPayload)

    override fun displayModel(
        projection: SharedConversationDirectoryProjection?,
        contentPayload: RaftThreadScreenPayload
    ): ThreadHeaderDisplayModel {
        val matchingContent = contentPayload.takeIf(::acceptsContentPayload)
        return projection?.takeIf(::acceptsForDisplay)
            ?.let { accepted ->
                routePayload.threadHeaderDisplayModelFromDirectory(
                    projection = accepted,
                    matchingContentPayload = matchingContent,
                )
            }
            ?: (matchingContent ?: routePayload).threadHeaderFallbackDisplayModel()
    }
}

private data class ReplyThreadHeaderProjectionInput(
    private val routePayload: RaftThreadScreenPayload,
    override val lookupIds: List<String>
) : ThreadHeaderProjectionInput {
    override val surfaceKind: String = RaftThreadSurfaceKind.ReplyThread

    override fun accepts(projection: SharedConversationDirectoryProjection): Boolean =
        routePayload.acceptsThreadHeaderDirectoryProjection(projection)

    override fun acceptsForDisplay(projection: SharedConversationDirectoryProjection): Boolean =
        accepts(projection) && projection.replyThreadParentSubtitle() != null

    override fun acceptsContentPayload(contentPayload: RaftThreadScreenPayload): Boolean =
        routePayload.acceptsReplyHeaderContentPayload(contentPayload)

    override fun displayModel(
        projection: SharedConversationDirectoryProjection?,
        contentPayload: RaftThreadScreenPayload
    ): ThreadHeaderDisplayModel {
        val matchingContent = contentPayload.takeIf(::acceptsContentPayload)
        return projection?.takeIf(::acceptsForDisplay)
            ?.let { accepted ->
                routePayload.threadHeaderDisplayModelFromDirectory(
                    projection = accepted,
                    matchingContentPayload = matchingContent,
                )
            }
            ?: (matchingContent ?: routePayload).threadHeaderFallbackDisplayModel()
    }
}

/**
 * Header display with the known-entity candidate tier. Precedence: the accepted directory
 * projection (hub, includes destination canonical detail) > the page's own loaded title >
 * [knownCandidate] (in-memory hub/Home/Activity/Members row matched to this route's
 * account+server+id) > identity-matched loading payload fields > the generic fallback.
 * A candidate therefore only fills the first frames before canonical state exists and can
 * never override it, and a mismatched [contentPayload] from a previous conversation is
 * never read.
 */
internal fun ThreadHeaderProjectionInput.displayModelWithKnownCandidate(
    projection: SharedConversationDirectoryProjection?,
    contentPayload: RaftThreadScreenPayload,
    knownCandidate: SharedConversationDirectoryProjection?,
): ThreadHeaderDisplayModel {
    val accepted = projection?.takeIf(::acceptsForDisplay)
    if (accepted != null) return displayModel(accepted, contentPayload)
    val contentMatchesRoute = acceptsContentPayload(contentPayload)
    if (contentMatchesRoute && contentPayload.loadedConversationHeaderTitleOrNull() != null) {
        return displayModel(null, contentPayload)
    }
    val acceptedKnown = knownCandidate?.takeIf(::acceptsForDisplay)
    if (acceptedKnown != null) {
        val fromKnown = displayModel(acceptedKnown, contentPayload)
        if (
            contentMatchesRoute &&
            surfaceKind == RaftThreadSurfaceKind.Channel &&
            fromKnown.subtitle == null
        ) {
            val fallbackSubtitle = contentPayload.candidateConversationHeaderSubtitleOrNull()
            if (fallbackSubtitle != null) {
                return fromKnown.copy(subtitle = fallbackSubtitle)
            }
        }
        return fromKnown
    }
    return displayModel(null, contentPayload)
}

internal fun RaftThreadScreenPayload.threadHeaderFallbackDisplayModel(): ThreadHeaderDisplayModel =
    threadHeaderFallbackDisplayModel(fallbackDmPeerIdentity = null)

private fun RaftThreadScreenPayload.threadHeaderFallbackDisplayModel(
    fallbackDmPeerIdentity: MemberDetailIdentity?,
): ThreadHeaderDisplayModel {
    return when (surfaceKind) {
        RaftThreadSurfaceKind.DirectMessage -> {
            val titleCandidate =
                candidateConversationHeaderTitleOrNull()
                    ?: candidateDirectMessageHeaderPeerNameOrNull()
            val displayTitle = threadHeaderDisplayTitle(titleCandidate, surfaceKind)
            ThreadHeaderDisplayModel(
                title = displayTitle,
                subtitle = null,
                surfaceKind = surfaceKind,
                channelKind = channelKind,
                dmPeerAvatarWireValue = dmPeerAvatarUrl?.takeIf { it.isNotBlank() },
                dmPeerAvatarLabel =
                    dmPeerAvatarLabel
                        ?.takeIf { it.isNotBlank() }
                        ?.takeUnless { titleCandidate == null && dmPeerName?.isGenericThreadHeaderFallbackLabel() == true }
                        ?: displayTitle.take(2).uppercase(),
                dmPeerIdentity = dmPeerIdentity ?: fallbackDmPeerIdentity
            )
        }
        RaftThreadSurfaceKind.Channel -> {
            val titleCandidate = candidateConversationHeaderTitleOrNull()
            ThreadHeaderDisplayModel(
                title = threadHeaderDisplayTitle(titleCandidate, surfaceKind),
                subtitle = candidateConversationHeaderSubtitleOrNull(),
                surfaceKind = surfaceKind,
                channelKind = channelKind
            )
        }
        else ->
            ThreadHeaderDisplayModel(
                title = threadHeaderDisplayTitle(null, surfaceKind),
                // A reply route/content slice carries parent identity, not authoritative
                // parent display state. Keep the subtitle empty until the directory resolves
                // the exact parent canonical id; a readable guess is still a misidentity.
                subtitle = null,
                surfaceKind = surfaceKind,
                channelKind = channelKind
            )
    }
}

internal fun RaftThreadScreenPayload.threadHeaderDisplayModelFromDirectory(
    projection: SharedConversationDirectoryProjection?,
): ThreadHeaderDisplayModel =
    threadHeaderDisplayModelFromDirectory(projection = projection, matchingContentPayload = null)

private fun RaftThreadScreenPayload.threadHeaderDisplayModelFromDirectory(
    projection: SharedConversationDirectoryProjection?,
    matchingContentPayload: RaftThreadScreenPayload?,
): ThreadHeaderDisplayModel {
    val directory = projection?.takeIf(::acceptsThreadHeaderDirectoryProjection)
    if (directory == null) return (matchingContentPayload ?: this).threadHeaderFallbackDisplayModel(dmPeerIdentity)
    return when (surfaceKind) {
        RaftThreadSurfaceKind.DirectMessage -> {
            val displayTitle = threadHeaderDisplayTitle(directory.title, surfaceKind)
            val resolvedPeerIdentity =
                directory.peerIdentity
                    ?: matchingContentPayload?.dmPeerIdentity
                    ?: dmPeerIdentity
            val resolvedAvatarWireValue =
                directory.avatarWireValue
                    ?: matchingContentPayload?.dmPeerAvatarUrl?.takeIf { it.isNotBlank() }
                    ?: dmPeerAvatarUrl?.takeIf { it.isNotBlank() }
            ThreadHeaderDisplayModel(
                title = displayTitle,
                subtitle = null,
                surfaceKind = surfaceKind,
                channelKind = directory.channelKind,
                dmPeerAvatarWireValue = resolvedAvatarWireValue,
                dmPeerAvatarLabel =
                    directory.avatarLabel.takeIf { it.isNotBlank() }
                        ?: displayTitle.take(2).uppercase(),
                dmPeerIdentity = resolvedPeerIdentity
            )
        }
        RaftThreadSurfaceKind.Channel ->
            ThreadHeaderDisplayModel(
                title = threadHeaderDisplayTitle(directory.title, surfaceKind),
                subtitle = directory.subtitle?.takeIf { it.isNotBlank() },
                surfaceKind = surfaceKind,
                channelKind = directory.channelKind,
                bridgeProvider = directory.bridgeProvider,
                bridgeSyncProblem = directory.bridgeSyncProblem,
                bridgeSyncReason = directory.bridgeSyncReason,
                channelGuestVisible = directory.guestVisible,
                channelHasExternalRelation = directory.hasExternalRelation,
                channelArchived = directory.archived
            )
        RaftThreadSurfaceKind.ReplyThread ->
            ThreadHeaderDisplayModel(
                title = threadHeaderDisplayTitle(null, surfaceKind),
                subtitle = directory.replyThreadParentSubtitle(),
                surfaceKind = surfaceKind,
                replyParentDmPeerIdentity =
                    directory.peerIdentity?.takeIf { directory.surfaceKind == RaftThreadSurfaceKind.DirectMessage },
                channelKind = directory.channelKind.normalizedHeaderChannelKind()
                    ?: parentChannelKind.normalizedHeaderChannelKind()
                    ?: channelKind
            )
        else ->
            (matchingContentPayload ?: this).threadHeaderFallbackDisplayModel(dmPeerIdentity)
    }
}

private fun RaftThreadScreenPayload.loadedConversationHeaderTitleOrNull(): String? {
    if (!hasLoadedConversationHeaderContent() && !isTaskConversationSurface()) return null
    return threadHeaderSafeTitleOrNull(title, conversationHeaderIdentityIds())
        ?.takeUnless { it.isGenericThreadHeaderFallbackLabel() }
}

private fun RaftThreadScreenPayload.candidateConversationHeaderTitleOrNull(): String? {
    if (!allowsCandidateConversationHeaderFields() && !isTaskConversationSurface()) return null
    return threadHeaderSafeTitleOrNull(title, conversationHeaderIdentityIds())
        ?.takeUnless { it.isGenericThreadHeaderFallbackLabel() }
}

private fun RaftThreadScreenPayload.candidateDirectMessageHeaderPeerNameOrNull(): String? {
    if (surfaceKind != RaftThreadSurfaceKind.DirectMessage || !allowsCandidateConversationHeaderFields()) return null
    return threadHeaderSafeTitleOrNull(dmPeerName, conversationHeaderIdentityIds())
        ?.takeUnless { it.isGenericThreadHeaderFallbackLabel() }
}

private fun RaftThreadScreenPayload.candidateConversationHeaderSubtitleOrNull(): String? {
    if (!allowsCandidateConversationHeaderFields()) return null
    val candidate = subtitle?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (threadHeaderIdentityLikeTitle(candidate, conversationHeaderIdentityIds())) return null
    return subtitle.takeIf { it.isNotBlank() }
}

private fun RaftThreadScreenPayload.hasLoadedConversationHeaderContent(): Boolean =
    status == "content" || status == "empty"

private fun RaftThreadScreenPayload.allowsCandidateConversationHeaderFields(): Boolean =
    hasLoadedConversationHeaderContent() || status == "loading"

private fun RaftThreadScreenPayload.conversationHeaderIdentityIds(): Set<String> {
    val peerId = dmPeerIdentity?.memberId?.value?.trim()?.takeIf { it.isNotBlank() }
    return if (peerId == null) {
        conversationHeaderLookupIds().toSet()
    } else {
        conversationHeaderLookupIds().toSet() + peerId
    }
}

private fun RaftThreadScreenPayload.acceptsChannelHeaderContentPayload(
    contentPayload: RaftThreadScreenPayload,
): Boolean {
    if (contentPayload.surfaceKind != RaftThreadSurfaceKind.Channel) return false
    if (isTaskConversationSurface() != contentPayload.isTaskConversationSurface()) return false
    val targetChannelId = resolveThreadRouteIdentity().timelineChannelId
    val contentChannelId = contentPayload.resolveThreadRouteIdentity().timelineChannelId
    if (targetChannelId != null) {
        if (contentChannelId != targetChannelId) return false
    } else {
        if (contentChannelId != null) return false
        if (instanceId.isNotBlank() && contentPayload.instanceId.isNotBlank() && instanceId != contentPayload.instanceId) {
            return false
        }
    }
    val targetKind =
        resolveThreadRouteIdentity().channelKind.normalizedHeaderChannelKind()
            ?: channelKind.normalizedHeaderChannelKind()
    val candidateKind =
        contentPayload.resolveThreadRouteIdentity().channelKind.normalizedHeaderChannelKind()
            ?: contentPayload.channelKind.normalizedHeaderChannelKind()
    if (
        targetKind != null &&
        targetKind != RaftThreadSurfaceKind.Channel &&
        candidateKind != null &&
        candidateKind != RaftThreadSurfaceKind.Channel &&
        targetKind != candidateKind &&
        !areCompatibleRegularChannelKinds(targetKind, candidateKind)
    ) {
        return false
    }
    return true
}

private fun RaftThreadScreenPayload.acceptsDirectMessageHeaderContentPayload(
    contentPayload: RaftThreadScreenPayload,
): Boolean {
    if (contentPayload.surfaceKind != RaftThreadSurfaceKind.DirectMessage) return false
    val targetChannelId = resolveThreadRouteIdentity().timelineChannelId
    val contentChannelId = contentPayload.resolveThreadRouteIdentity().timelineChannelId
    if (targetChannelId != null) {
        if (contentChannelId != targetChannelId) return false
    } else {
        if (contentChannelId != null) return false
        if (instanceId.isNotBlank() && contentPayload.instanceId.isNotBlank() && instanceId != contentPayload.instanceId) {
            return false
        }
    }
    val targetPeer = dmPeerIdentity
    val contentPeer = contentPayload.dmPeerIdentity
    if (targetPeer != null && contentPeer != null) {
        if (targetPeer.kind != contentPeer.kind) return false
        if (targetPeer.memberId.value.trim() != contentPeer.memberId.value.trim()) return false
        val targetPeerServer = targetPeer.sourceServerId?.value?.trim()?.takeIf(String::isNotBlank)
        val contentPeerServer = contentPeer.sourceServerId?.value?.trim()?.takeIf(String::isNotBlank)
        if (targetPeerServer != null && contentPeerServer != null && targetPeerServer != contentPeerServer) {
            return false
        }
    }
    return true
}

private fun RaftThreadScreenPayload.acceptsReplyHeaderContentPayload(
    contentPayload: RaftThreadScreenPayload,
): Boolean {
    if (contentPayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread) return false
    val targetParentId = parentChannelId?.trim()?.takeIf(String::isNotBlank)
    val contentParentId = contentPayload.parentChannelId?.trim()?.takeIf(String::isNotBlank)
    if (targetParentId != null && contentParentId != null && targetParentId != contentParentId) return false
    val targetParentSurface = parentSurfaceKind.parsedThreadParentSurfaceKindOrNull()
    val contentParentSurface = contentPayload.parentSurfaceKind.parsedThreadParentSurfaceKindOrNull()
    if (targetParentSurface != null && contentParentSurface != null && targetParentSurface != contentParentSurface) {
        return false
    }
    return resolveThreadRouteIdentity().canRetainThreadPageFor(contentPayload.resolveThreadRouteIdentity())
}

internal fun RaftThreadScreenPayload.acceptsThreadHeaderDirectoryProjection(
    projection: SharedConversationDirectoryProjection
): Boolean =
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
        acceptsReplyThreadParentHeaderProjection(projection)
    } else {
        acceptsConversationHeaderProjection(projection)
    }

internal fun RaftThreadScreenPayload.acceptsConversationHeaderProjection(
    projection: SharedConversationDirectoryProjection
): Boolean {
    if (projection.surfaceKind != surfaceKind) return false
    if (surfaceKind != RaftThreadSurfaceKind.Channel) return true
    val payloadChannelKind =
        resolveThreadRouteIdentity().channelKind.normalizedHeaderChannelKind()
            ?: channelKind.normalizedHeaderChannelKind()
    if (payloadChannelKind == null || payloadChannelKind == RaftThreadSurfaceKind.Channel) return true
    val projectionKind = projection.channelKind.normalizedHeaderChannelKind()
    return projectionKind == payloadChannelKind ||
        areCompatibleRegularChannelKinds(payloadChannelKind, projectionKind)
}

private fun RaftThreadScreenPayload.acceptsReplyThreadParentHeaderProjection(
    projection: SharedConversationDirectoryProjection
): Boolean {
    // Parent shape parses through the #417 contract (accepts "direct" -> dm). An
    // unresolvable parent shape REJECTS enrichment instead of guessing Channel — the
    // header keeps its neutral payload fallback (§5: display degradation over displayed
    // misidentity; this was the last live identity fallback in the codebase, t432 PR-A).
    val resolvedParentSurfaceKind =
        parentSurfaceKind.parsedThreadParentSurfaceKindOrNull() ?: return false
    if (projection.surfaceKind != resolvedParentSurfaceKind) return false
    val exactParentChannelId = parentChannelId?.trim()?.takeIf { it.isNotBlank() } ?: return false
    if (projection.canonicalChannelId.trim() != exactParentChannelId) return false
    if (resolvedParentSurfaceKind != RaftThreadSurfaceKind.Channel) return true
    val parentKind = parentChannelKind.normalizedHeaderChannelKind()
    if (parentKind == null || parentKind == RaftThreadSurfaceKind.Channel) return true
    val projectionKind = projection.channelKind.normalizedHeaderChannelKind()
    return projectionKind == parentKind ||
        areCompatibleRegularChannelKinds(parentKind, projectionKind)
}

private fun SharedConversationDirectoryProjection.replyThreadParentSubtitle(): String? =
    when (surfaceKind) {
        RaftThreadSurfaceKind.DirectMessage -> directMessageReplyThreadSubtitle(title)
        else ->
            existingThreadChannelHeaderSubtitle(subtitle)
                ?: threadChannelHeaderSubtitle(title)
    }

private fun directMessageReplyThreadSubtitle(title: String?): String? {
    val display = threadHeaderSafeTitleOrNull(title)?.removePrefix("@")
        ?: return null
    return "@$display"
}

/**
 * The App Bot whose DM this conversation is (the DM itself, or a reply thread in it): the peer
 * the composer checks for a removed App Bot (botiverse/slock #11303 / #11321). Agents only.
 */
internal fun ThreadHeaderDisplayModel.composerDmAgentPeerId(): String? {
    val peer =
        when (surfaceKind) {
            RaftThreadSurfaceKind.DirectMessage -> dmPeerIdentity
            RaftThreadSurfaceKind.ReplyThread -> replyParentDmPeerIdentity
            else -> null
        } ?: return null
    if (peer.kind != MemberKind.Agent) return null
    return peer.memberId.value.trim().takeIf { it.isNotBlank() }
}

internal fun ThreadHeaderDisplayModel.threadComposerMentionScopeChannelLabel(): String? =
    when (surfaceKind) {
        RaftThreadSurfaceKind.ReplyThread ->
            existingThreadChannelHeaderSubtitle(subtitle)
                ?: threadChannelHeaderSubtitle(title)
        RaftThreadSurfaceKind.DirectMessage ->
            title.takeIf { it.isNotBlank() }?.let { raw ->
                if (raw.startsWith("@")) raw else "@${raw.removePrefix("@")}"
            }
        else -> title.takeIf { it.isNotBlank() }
    }

internal fun RaftThreadScreenPayload.withConversationAccessFallback(
    fallback: ConversationAccessCandidate?
): RaftThreadScreenPayload {
    fallback ?: return this
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) return this
    if (!acceptsConversationAccessCandidate(fallback)) return this
    return if (!fallback.joined) {
        copy(
            joined = false,
            canSend = fallback.permissions.canSend,
            composer = composer.copy(enabled = false)
        )
    } else {
        this
    }
}

internal fun RaftThreadScreenPayload.acceptsConversationAccessCandidate(
    candidate: ConversationAccessCandidate
): Boolean {
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread || candidate.surfaceKind != surfaceKind) return false
    val lookupIds = conversationHeaderLookupIds()
    return lookupIds.any(candidate.ids::contains)
}

internal fun RaftThreadScreenPayload.conversationHeaderLookupIds(): List<String> =
    listOfNotNull(
        parentChannelId,
        streamChannelId,
        sourceThreadId
    ).mapNotNull { id -> id.takeIf { it.isNotBlank() } }

internal fun SharedConversationDirectoryProjection.toConversationAccessCandidate(): ConversationAccessCandidate =
    ConversationAccessCandidate(
        ids = (aliases + canonicalChannelId).filter { it.isNotBlank() }.toSet(),
        conversationKind = conversationKind,
        surfaceKind = surfaceKind,
        joined = joined,
        archived = archived,
        permissions = permissions
    )

private fun String?.normalizedHeaderChannelKind(): String? =
    this?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

private fun String?.headerDiagnosticValue(maxLength: Int = 120): String =
    this
        ?.replace('\n', ' ')
        ?.replace('\r', ' ')
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.take(maxLength)
        ?: "null"

private fun MemberDetailIdentity?.headerDiagnosticValue(): String =
    this
        ?.let { identity ->
            "${identity.kind.name}:${identity.memberId.value}@${identity.sourceServerId?.value.orEmpty()}"
        }
        .headerDiagnosticValue()

private fun String?.headerAvatarDiagnosticValue(): String =
    this.headerDiagnosticValue(maxLength = 180)

private fun Iterable<String>.headerDiagnosticList(maxItems: Int = 8): String {
    val values = map { it.headerDiagnosticValue() }
    val visible = values.take(maxItems)
    val suffix = if (values.size > maxItems) "+${values.size - maxItems}" else ""
    return visible.joinToString(prefix = "[", postfix = "]$suffix")
}
