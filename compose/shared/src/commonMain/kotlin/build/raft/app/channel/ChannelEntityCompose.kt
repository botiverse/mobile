package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import build.raft.app.components.channelOnPublicPage
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelEntityStoreState
import build.raft.app.data.ChannelPendingPatchOverlay
import build.raft.app.data.RaftDataStoreRegistry
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.model.ConversationKind
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/**
 * Resolved display projection of a non-DM channel for leaf Compose surfaces (`rememberChannelDisplay`),
 * backed by [SharedChannelEntityStore] when loaded and gracefully falling back to caller-provided
 * route/row metadata while unloaded (e.g. cold start, standalone UI tests, visual fixtures).
 */
@Immutable
internal data class ChannelDisplayModel(
    val name: String,
    val description: String?,
    val channelType: String,
    val conversationKind: ConversationKind,
    val visitorVisible: Boolean,
    val archived: Boolean,
    val hasExternalRelation: Boolean,
    val bridgeProvider: String?,
    val bridgeSyncProblem: RaftBridgeSyncProblem?,
    val bridgeSyncReason: RaftBridgeSyncReason?,
    val hasAnnouncement: Boolean,
    val isCanonicalLoaded: Boolean,
) {
    /** Compatibility alias matching `HomeChannelRow.guestVisible`. */
    val guestVisible: Boolean
        get() = visitorVisible

    val isPrivate: Boolean
        get() = channelType == "private"

    val isJoint: Boolean
        get() = channelType == "joint" || conversationKind == ConversationKind.Joint

    /**
     * Resolves the canonical [RaftChannelKindGlyph] dynamically against [serverPublicPageLive].
     * Mirrors web `ChannelIcon`: loaded records use [raftChannelRecordKindGlyph]; unloaded
     * fallbacks without record hints draw type alone ([raftChannelKindGlyph], so an unloaded joint
     * channel draws git-branch, never External).
     */
    fun kindGlyph(serverPublicPageLive: Boolean): RaftChannelKindGlyph {
        val onPublicPage = channelOnPublicPage(serverPublicPageLive, channelType, visitorVisible, archived)
        return if (isCanonicalLoaded || hasExternalRelation || !bridgeProvider.isNullOrBlank()) {
            raftChannelRecordKindGlyph(
                channelType = channelType,
                onPublicPage = onPublicPage,
                hasExternalRelation = hasExternalRelation,
                bridgeProvider = bridgeProvider,
            )
        } else {
            raftChannelKindGlyph(
                channelType = channelType,
                onPublicPage = onPublicPage,
            )
        }
    }
}

/** Resolves the canonical [RaftChannelKindGlyph] of a [CanonicalChannelEntity]. */
internal fun CanonicalChannelEntity.raftChannelKindGlyph(serverPublicPageLive: Boolean): RaftChannelKindGlyph {
    val type = if (conversationKind == ConversationKind.Joint) JointChannelKindWireValue else channelType
    return raftChannelRecordKindGlyph(
        channelType = type,
        onPublicPage = channelOnPublicPage(serverPublicPageLive, type, visitorVisible, archived),
        hasExternalRelation = hasExternalRelation,
        bridgeProvider = bridgeProvider,
    )
}

/**
 * Snapshot-friendly lookup handle carried by [LocalChannelEntityStore].
 *
 * The provider hoists `State<ChannelEntityStoreState>` ONCE without reading `.value` at the root.
 * Leaf hooks (`rememberChannelEntity`, `rememberChannelDisplay`, `rememberChannelKindGlyph`) read
 * [readEntity] / [readPendingPatch] exclusively inside `derivedStateOf`, so mutating channel A
 * recomposes only leaves subscribed to channel A (zero root or sibling recompositions).
 */
@Stable
internal interface ChannelEntityComposeSource {
    fun readEntity(serverId: String?, channelId: String?): CanonicalChannelEntity?

    fun readPendingPatch(serverId: String?, channelId: String?): ChannelPendingPatchOverlay? = null

    fun readServerEntities(serverId: String?): Map<String, CanonicalChannelEntity> = emptyMap()

    fun readServerPendingPatches(serverId: String?): Map<String, ChannelPendingPatchOverlay> = emptyMap()

    fun isDirectlyBackedBy(store: SharedChannelEntityStore): Boolean = false
}

/**
 * Constant non-snapshot default for [LocalChannelEntityStore]: deliberately holds NO Compose
 * `StateObject` / `mutableStateOf` so accessing top-level helpers in this file off the main thread
 * during cold start can never trigger `SnapshotKt.readError` (`#proj-mobile:#264`).
 */
internal object EmptyChannelEntityComposeSource : ChannelEntityComposeSource {
    override fun readEntity(serverId: String?, channelId: String?): CanonicalChannelEntity? = null

    override fun readPendingPatch(serverId: String?, channelId: String?): ChannelPendingPatchOverlay? = null
}

/**
 * Ambient process-wide [SharedChannelEntityStore] source (`#proj-mobile:#778`), provided at every
 * `RaftCmpRoot` (main shell, secondary Desktop/iPad windows, pushed pages, wide `RaftOverlayScene`
 * modal lightboxes, global overlays), `RaftPagerHost`, and authenticated screen roots.
 */
internal val LocalChannelEntityStore =
    staticCompositionLocalOf<ChannelEntityComposeSource> { EmptyChannelEntityComposeSource }

@Stable
private class SnapshotBackedChannelEntityComposeSource(
    private val directoryState: State<ChannelEntityStoreState>,
    private val directStoreProvider: () -> SharedChannelEntityStore?,
) : ChannelEntityComposeSource {
    override fun readEntity(serverId: String?, channelId: String?): CanonicalChannelEntity? =
        directoryState.value.entityOf(serverId, channelId)

    override fun readPendingPatch(serverId: String?, channelId: String?): ChannelPendingPatchOverlay? =
        directoryState.value.pendingPatchOf(serverId, channelId)

    override fun readServerEntities(serverId: String?): Map<String, CanonicalChannelEntity> =
        directoryState.value.forServer(serverId)

    override fun readServerPendingPatches(serverId: String?): Map<String, ChannelPendingPatchOverlay> =
        directoryState.value.pendingPatchesForServer(serverId)

    override fun isDirectlyBackedBy(store: SharedChannelEntityStore): Boolean =
        directStoreProvider() === store
}

/**
 * Hoists [store.state] into a Compose [State] ONCE without reading `.value` in the caller's scope,
 * wrapping it in a stable [ChannelEntityComposeSource].
 */
@Composable
internal fun rememberChannelEntityComposeSource(
    store: SharedChannelEntityStore,
): ChannelEntityComposeSource {
    val directoryState: State<ChannelEntityStoreState> = store.state.collectAsState()
    return remember(store, directoryState) {
        SnapshotBackedChannelEntityComposeSource(
            directoryState = directoryState,
            directStoreProvider = { store },
        )
    }
}

/**
 * Reuses the enclosing [LocalChannelEntityStore] source when it is already directly backed by
 * [store], otherwise hoists [store.state] via [rememberChannelEntityComposeSource] without reading
 * `.value` in the provider scope. Ideal for `CompositionLocalProvider(...)` lists alongside other
 * screen locals.
 */
@Composable
internal fun rememberChannelEntityComposeSourceOrAmbient(
    store: SharedChannelEntityStore,
): ChannelEntityComposeSource {
    val ambient = LocalChannelEntityStore.current
    return if (ambient.isDirectlyBackedBy(store)) {
        ambient
    } else {
        rememberChannelEntityComposeSource(store)
    }
}

/**
 * Provides [store] via [LocalChannelEntityStore] unless an enclosing root already binds the exact
 * same [store] instance (avoiding duplicate `collectAsState` subscriptions across nested panes).
 */
@Composable
internal fun ProvideChannelEntityStore(
    store: SharedChannelEntityStore,
    content: @Composable () -> Unit,
) {
    if (LocalChannelEntityStore.current.isDirectlyBackedBy(store)) {
        content()
        return
    }
    val source = rememberChannelEntityComposeSource(store)
    CompositionLocalProvider(LocalChannelEntityStore provides source, content = content)
}

/**
 * Root provider mounted inside every `RaftCmpRoot` (via `RaftCmpRouter.installRootContentWrapper`)
 * and `RaftPagerHost`. Subscribes to [RaftDataStoreRegistry.currentProvider] without eagerly
 * instantiating `RaftSharedStoreProvider` on unauthenticated screens or unit tests, and without
 * reading `State.value` at the root so channel updates never trigger root recompositions.
 *
 * Preserves any enclosing custom/test [LocalChannelEntityStore] override.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun ProvideProcessChannelEntityStore(
    content: @Composable () -> Unit,
) {
    if (LocalChannelEntityStore.current !== EmptyChannelEntityComposeSource) {
        content()
        return
    }
    val initialStore = remember { RaftDataStoreRegistry.currentOrNull()?.channelEntityStore }
    val stateFlow =
        remember {
            RaftDataStoreRegistry.currentProvider.flatMapLatest { provider ->
                provider?.channelEntityStore?.state ?: flowOf(ChannelEntityStoreState.Empty)
            }
        }
    val directoryState: State<ChannelEntityStoreState> =
        stateFlow.collectAsState(
            initial = remember(initialStore) { initialStore?.state?.value ?: ChannelEntityStoreState.Empty },
        )
    val source =
        remember(directoryState) {
            SnapshotBackedChannelEntityComposeSource(
                directoryState = directoryState,
                directStoreProvider = { RaftDataStoreRegistry.currentProvider.value?.channelEntityStore },
            )
        }
    CompositionLocalProvider(LocalChannelEntityStore provides source, content = content)
}

/**
 * Narrow leaf subscription to one canonical channel in [LocalChannelEntityStore] (mobile
 * counterpart to web `useStoredChannel(channelId)`). Always takes an explicit [serverId] so
 * cross-server drawers and secondary windows never read the wrong server.
 */
@Composable
internal fun rememberChannelEntity(
    serverId: String?,
    channelId: String?,
): CanonicalChannelEntity? {
    val source = LocalChannelEntityStore.current
    return remember(source, serverId, channelId) {
        derivedStateOf { source.readEntity(serverId, channelId) }
    }.value
}

/**
 * Narrow leaf subscription to one channel's display metadata, overlaying [LocalChannelEntityStore]
 * (or any pending pre-fetch patch) over caller-supplied fallback fields.
 */
@Composable
internal fun rememberChannelDisplay(
    serverId: String?,
    channelId: String?,
    fallbackName: String = "",
    fallbackType: String? = null,
    fallbackDescription: String? = null,
    fallbackVisitorVisible: Boolean = false,
    fallbackArchived: Boolean = false,
    fallbackHasExternalRelation: Boolean = false,
    fallbackBridgeProvider: String? = null,
): ChannelDisplayModel {
    val source = LocalChannelEntityStore.current
    return remember(
        source,
        serverId,
        channelId,
        fallbackName,
        fallbackType,
        fallbackDescription,
        fallbackVisitorVisible,
        fallbackArchived,
        fallbackHasExternalRelation,
        fallbackBridgeProvider,
    ) {
        derivedStateOf {
            resolveChannelDisplayModel(
                entity = source.readEntity(serverId, channelId),
                pendingPatch = source.readPendingPatch(serverId, channelId),
                fallbackName = fallbackName,
                fallbackType = fallbackType,
                fallbackDescription = fallbackDescription,
                fallbackVisitorVisible = fallbackVisitorVisible,
                fallbackArchived = fallbackArchived,
                fallbackHasExternalRelation = fallbackHasExternalRelation,
                fallbackBridgeProvider = fallbackBridgeProvider,
            )
        }
    }.value
}

/**
 * Narrow leaf subscription to one channel's [RaftChannelKindGlyph], computed dynamically against
 * [serverPublicPageLive] and falling back cleanly to [fallbackType] when the channel is not loaded.
 */
@Composable
internal fun rememberChannelKindGlyph(
    serverId: String?,
    channelId: String?,
    fallbackType: String? = null,
    serverPublicPageLive: Boolean = false,
): RaftChannelKindGlyph {
    val source = LocalChannelEntityStore.current
    return remember(source, serverId, channelId, fallbackType, serverPublicPageLive) {
        derivedStateOf {
            val entity = source.readEntity(serverId, channelId)
            if (entity != null) {
                entity.raftChannelKindGlyph(serverPublicPageLive)
            } else {
                val pending = source.readPendingPatch(serverId, channelId)
                val resolvedType = pending?.channelType ?: fallbackType
                val resolvedName = pending?.name.orEmpty()
                val resolvedVisitorVisible = pending?.expectedVisitorVisibleFor(resolvedName) ?: false
                val resolvedArchived = pending?.archived ?: false
                raftChannelKindGlyph(
                    channelType = resolvedType,
                    onPublicPage =
                        channelOnPublicPage(
                            serverPublicPageLive = serverPublicPageLive,
                            channelKind = resolvedType,
                            guestVisible = resolvedVisitorVisible,
                            archived = resolvedArchived,
                        ),
                )
            }
        }
    }.value
}

internal fun resolveChannelDisplayModel(
    entity: CanonicalChannelEntity?,
    pendingPatch: ChannelPendingPatchOverlay?,
    fallbackName: String,
    fallbackType: String?,
    fallbackDescription: String?,
    fallbackVisitorVisible: Boolean,
    fallbackArchived: Boolean,
    fallbackHasExternalRelation: Boolean,
    fallbackBridgeProvider: String?,
): ChannelDisplayModel {
    if (entity != null) {
        return ChannelDisplayModel(
            name = entity.name,
            description = entity.description,
            channelType = entity.channelType,
            conversationKind = entity.conversationKind,
            visitorVisible = entity.visitorVisible,
            archived = entity.archived,
            hasExternalRelation = entity.hasExternalRelation,
            bridgeProvider = entity.bridgeProvider,
            bridgeSyncProblem = entity.bridgeSyncProblem,
            bridgeSyncReason = entity.bridgeSyncReason,
            hasAnnouncement = entity.hasAnnouncement,
            isCanonicalLoaded = true,
        )
    }
    val cleanFallbackName = fallbackName.trim().removePrefix("#").trim()
    val cleanFallbackDesc = fallbackDescription?.trim()?.takeIf { it.isNotEmpty() }
    val cleanFallbackType = fallbackType.normalizedNonDmChannelTypeOrNull() ?: "channel"
    val cleanFallbackBridge = fallbackBridgeProvider?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (pendingPatch != null) {
        val resolvedName = pendingPatch.name ?: cleanFallbackName
        val resolvedType = pendingPatch.channelType ?: cleanFallbackType
        val resolvedKind = if (resolvedType == "joint") ConversationKind.Joint else ConversationKind.Channel
        val resolvedDescription = if (pendingPatch.updateDescription) pendingPatch.description else cleanFallbackDesc
        val resolvedVisitorVisible =
            pendingPatch.expectedVisitorVisibleFor(resolvedName)
                ?: if (resolvedType == "private" && !resolvedName.equals("all", ignoreCase = true)) {
                    false
                } else {
                    fallbackVisitorVisible
                }
        val resolvedArchived = pendingPatch.archived ?: fallbackArchived
        return ChannelDisplayModel(
            name = resolvedName,
            description = resolvedDescription,
            channelType = resolvedType,
            conversationKind = resolvedKind,
            visitorVisible = resolvedVisitorVisible,
            archived = resolvedArchived,
            hasExternalRelation = fallbackHasExternalRelation,
            bridgeProvider = cleanFallbackBridge,
            bridgeSyncProblem = null,
            bridgeSyncReason = null,
            hasAnnouncement = pendingPatch.hasAnnouncement ?: false,
            isCanonicalLoaded = false,
        )
    }
    val resolvedKind = if (cleanFallbackType == "joint") ConversationKind.Joint else ConversationKind.Channel
    val resolvedVisitorVisible =
        if (cleanFallbackType == "private" && !cleanFallbackName.equals("all", ignoreCase = true)) {
            false
        } else {
            fallbackVisitorVisible
        }
    return ChannelDisplayModel(
        name = cleanFallbackName,
        description = cleanFallbackDesc,
        channelType = cleanFallbackType,
        conversationKind = resolvedKind,
        visitorVisible = resolvedVisitorVisible,
        archived = fallbackArchived,
        hasExternalRelation = fallbackHasExternalRelation,
        bridgeProvider = cleanFallbackBridge,
        bridgeSyncProblem = null,
        bridgeSyncReason = null,
        hasAnnouncement = false,
        isCanonicalLoaded = false,
    )
}
