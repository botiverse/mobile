package build.raft.app

import build.raft.app.data.AUTHENTICATED_ROUTE_AUTHORITY_CHANGED
import build.raft.app.data.ArchivedNameCollision
import build.raft.app.data.RENAME_CHANNEL_ARCHIVED_TYPES
import build.raft.app.data.archivedNameCollisionOrNull
import build.raft.app.data.AuthenticatedRouteAuthorityGateway
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.AuthenticatedRouteOperationRunner
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelActivityMuteSettings
import build.raft.app.data.ChannelEntityPatch
import build.raft.app.data.ChannelEntityStoreState
import build.raft.app.data.ChannelPendingPatchOverlay
import build.raft.app.data.ChannelProfileUpdateRequest
import build.raft.app.data.ChannelProfileUpdateResult
import build.raft.app.data.ChannelUpdateResult
import build.raft.app.data.ChannelVisibility
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.ErrorPresentationKey
import build.raft.app.data.RawServerMessagePriority
import build.raft.app.data.errorPresentation
import build.raft.app.data.failureServerCodeOrNull
import build.raft.app.data.failureTraceIdOrNull
import build.raft.app.data.usableServerRefusalMessage
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RealChannelRepository
import build.raft.app.data.RealConversationRepository
import build.raft.app.data.RealMemberRepository
import build.raft.app.data.RealSettingsRepository
import build.raft.app.data.ScreenError
import build.raft.app.data.SettingsServerSidebarOrderSnapshot
import build.raft.app.data.SettingsServerSidebarOrderUpdateRequest
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.SharedChannelAuthorityStore
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerChannelMembersHandoff
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftOfflineEmission
import build.raft.app.data.RaftOfflineResource
import build.raft.app.data.RaftOfflineResourceKey
import build.raft.app.data.RaftOfflineResourceSpec
import build.raft.app.data.RaftOfflineResourceStore
import build.raft.app.data.RaftOwnerScopedBoundedCache
import build.raft.app.data.StoredConversationDetailOwner
import build.raft.app.data.StoredConversationDetails
import build.raft.app.data.RaftOwnerScopedCacheOwner
import build.raft.app.data.ChannelSlackBridgeState
import build.raft.app.data.ImBridgeApiError
import build.raft.app.data.ImBridgeApiResult
import build.raft.app.data.ImBridgeChannelClient
import build.raft.app.data.ImBridgeChannelLinkRequest
import build.raft.app.data.ImBridgeChannelLinkResult
import build.raft.app.data.ImBridgeChannelState
import build.raft.app.data.ImBridgeConversationsPage
import build.raft.app.data.ImBridgeLinkRef
import build.raft.app.data.RealImBridgeChannelClient
import build.raft.app.data.SlackBridgeChannelPairingRepository
import build.raft.app.data.map
import build.raft.app.data.normalizedOrNull
import build.raft.app.data.toHomeChannelRow
import build.raft.app.data.typedPinnedOrLegacy
import build.raft.app.model.ChannelId
import build.raft.app.model.ChannelViewerAuthority
import build.raft.app.model.ChannelViewerAuthorityView
import build.raft.app.model.ConversationKind
import build.raft.app.model.ServerId
import build.raft.app.thread.ChannelProfileUpdateStatus
import build.raft.app.thread.dispatch
import build.raft.app.thread.key
import build.raft.app.thread.toThreadLaunchConversationIdentity
import build.raft.app.toThreadLaunchConversationIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

/** A Slack channel pick to apply on Save; [slackChannelId] null disconnects. */
internal data class ChannelSlackBridgeSelection(val slackChannelId: String?)

/** What Save changed: the profile as the server has it, and the Slack pick when it was applied. */
internal data class ChannelSettingsSaveResult(
    val profile: ChannelProfileUpdateResult,
    val slackBridge: ChannelSlackBridgeState?,
    val slackBridgeApplied: Boolean,
)

/** Save went through for the name / description but the Slack Bridge step did not (web `channel.bridge.partialFailure`). */
internal const val CHANNEL_SETTINGS_SLACK_BRIDGE_PARTIAL_FAILURE = "slack_bridge_partial_failure"

/** Unarchive from the archived-name warning failed (web `channel.create.failedUnarchive`, or the server's reason). */
internal const val CHANNEL_SETTINGS_ARCHIVED_UNARCHIVE_FAILED = "archived_name_unarchive_failed"

internal enum class ChannelSettingsLoadStatus {
    Loading,
    Content,
    Error,
    AuthorityRejected,
}

internal const val CHANNEL_SETTINGS_IDENTITY_MISMATCH = "channel_settings_identity_mismatch"

internal enum class ChannelSettingsAction {
    Mute,
    Pin,
    Profile,
    Visibility,
    Archive,
    Delete,
    /** Joint channels: `POST channels/:id/disconnect` takes the place of Delete (web EditChannelDialog). */
    Disconnect,
    /** `POST channels/:id/leave` (web ChatPanel `leaveChannel`). */
    Leave,
    /** `POST channels/:id/unarchive` (web EditChannelDialog `handleUnarchive`). */
    Unarchive,
    /** `PATCH channels/:id { visitorVisible }` (web ChannelVisitorVisibleField, slock #13860). */
    VisitorVisible,
}

internal sealed interface ChannelSettingsEffect {
    data class Failure(
        val action: ChannelSettingsAction,
        val code: String,
        val serverMessage: String? = null,
        val traceId: String? = null,
        val serverCode: String? = null,
    ) : ChannelSettingsEffect
    data class Updated(val action: ChannelSettingsAction) : ChannelSettingsEffect
    data object ProfileSaved : ChannelSettingsEffect
    data object Close : ChannelSettingsEffect

    /**
     * Web ArchivedNameCollisionBanner `onLeave` + `nav.toChannel`: leave settings for the archived
     * channel holding the name (Open Channel, read-only) or for it restored (Unarchive, [unarchived]).
     */
    data class OpenChannel(
        val conversation: ThreadLaunchConversationIdentity,
        val unarchived: Boolean,
    ) : ChannelSettingsEffect
}

internal data class ChannelSettingsSnapshot(
    val channel: HomeChannelRow,
    val sidebarOrder: SettingsServerSidebarOrderSnapshot,
    val canManage: Boolean,
    val memberSlice: SharedServerChannelMembersSlice,
    /** The Slack channel pick when the Slack Bridge is on and at `health`; null otherwise. */
    val slackBridge: ChannelSlackBridgeState? = null,
)

internal sealed interface ChannelSettingsSharedHandoff {
    data class Accepted(val snapshot: ChannelSettingsSnapshot) : ChannelSettingsSharedHandoff

    data object Unavailable : ChannelSettingsSharedHandoff

    data object Rejected : ChannelSettingsSharedHandoff
}

internal fun channelSettingsSharedHandoffSnapshot(
    owner: AuthenticatedRouteOwner,
    route: ChannelSettingsRoute,
    homeSnapshot: HomeSnapshot?,
    membersHandoff: SharedServerChannelMembersHandoff,
): ChannelSettingsSharedHandoff {
    val normalizedOwner = owner.normalizedOrNull() ?: return ChannelSettingsSharedHandoff.Rejected
    if (normalizedOwner.serverId != route.serverId.value.trim()) {
        return ChannelSettingsSharedHandoff.Rejected
    }
    val home = homeSnapshot ?: return ChannelSettingsSharedHandoff.Unavailable
    if (
        home.server.id.value.trim() != normalizedOwner.serverId ||
        home.currentMember.id.value.trim() != normalizedOwner.accountId
    ) {
        return ChannelSettingsSharedHandoff.Rejected
    }
    val channel =
        home.channels.firstOrNull { candidate ->
            candidate.channelId.value.trim() == route.channelId.value.trim()
        } ?: return ChannelSettingsSharedHandoff.Rejected
    val sidebarOrder = home.sidebarOrder ?: return ChannelSettingsSharedHandoff.Unavailable
    val acceptedMemberSlice =
        when (membersHandoff) {
            is SharedServerChannelMembersHandoff.Accepted -> membersHandoff.slice
            SharedServerChannelMembersHandoff.Unavailable ->
                SharedServerChannelMembersSlice(
                    environmentId = normalizedOwner.environmentId,
                    accountId = normalizedOwner.accountId,
                    serverId = normalizedOwner.serverId,
                    channelId = channel.channelId.value.trim(),
                    status = SharedServerMembersLoadStatus.InFlight,
                )
            SharedServerChannelMembersHandoff.Rejected -> return ChannelSettingsSharedHandoff.Rejected
        }
    if (
        acceptedMemberSlice.environmentId?.trim()?.trimEnd('/') != normalizedOwner.environmentId ||
        acceptedMemberSlice.accountId?.trim() != normalizedOwner.accountId ||
        acceptedMemberSlice.serverId?.trim() != normalizedOwner.serverId ||
        acceptedMemberSlice.channelId.trim() != channel.channelId.value.trim()
    ) {
        return ChannelSettingsSharedHandoff.Rejected
    }
    return ChannelSettingsSharedHandoff.Accepted(
        ChannelSettingsSnapshot(
            channel = channel,
            sidebarOrder = sidebarOrder,
            canManage = home.server.permissions.canManageSettings,
            memberSlice = acceptedMemberSlice,
        )
    )
}

private data class ChannelSettingsSnapshotCacheResource(
    val serverId: String,
    val channelId: String,
)

/**
 * The channel settings as last loaded, stored per account + server + channel (offline resource,
 * [ChannelSettingsResourceSpec]): a cold or offline open shows it read-only while the page refreshes, and a
 * failed refresh keeps it. Members and the Slack pick are not stored (they come with the refresh).
 */
@Serializable
internal data class ChannelSettingsRecord(
    val channel: HomeChannelRow,
    val sidebarOrder: SettingsServerSidebarOrderSnapshot,
    val canManage: Boolean,
)

internal val ChannelSettingsResourceSpec: RaftOfflineResourceSpec<String, ChannelSettingsRecord> =
    RaftOfflineResourceSpec(
        name = "channel_settings",
        version = 1,
        serializer = ChannelSettingsRecord.serializer(),
        paramsId = { channelId -> channelId },
        maxEntriesPerAccount = 64,
        maxBytesPerEntry = 256 * 1024,
    )

/**
 * The settings snapshot last shown per owner + channel, in memory; [stored] is the durable offline resource
 * behind it (and [storedDetails] the header's stored channel detail, which confirmed setting changes keep in
 * step). Both are wiped with every other offline resource on sign-out / lost access.
 */
internal class ChannelSettingsSnapshotCache(
    maxEntries: Int = 64,
    internal val stored: RaftOfflineResource<String, ChannelSettingsRecord>? = null,
    internal val storedDetails: StoredConversationDetails? = null,
) {
    private val cache =
        RaftOwnerScopedBoundedCache<ChannelSettingsSnapshotCacheResource, ChannelSettingsSnapshot>(
            maxEntries = maxEntries,
            acceptsResource = { owner, resource -> owner.serverId == resource.serverId },
            acceptsValue = { owner, resource, snapshot ->
                snapshot.matchesCacheIdentity(owner, resource)
            },
        )

    fun get(owner: AuthenticatedRouteOwner, route: ChannelSettingsRoute): ChannelSettingsSnapshot? {
        val cacheOwner = RaftOwnerScopedCacheOwner.from(owner) ?: return null
        val resource = cacheResource(cacheOwner, route) ?: return null
        return cache.get(cacheOwner, resource)
    }

    fun put(
        owner: AuthenticatedRouteOwner,
        route: ChannelSettingsRoute,
        snapshot: ChannelSettingsSnapshot,
    ): Boolean {
        val cacheOwner = RaftOwnerScopedCacheOwner.from(owner) ?: return false
        val resource = cacheResource(cacheOwner, route) ?: return false
        return cache.put(cacheOwner, resource, snapshot)
    }

    fun remove(owner: AuthenticatedRouteOwner, route: ChannelSettingsRoute) {
        val cacheOwner = RaftOwnerScopedCacheOwner.from(owner) ?: return
        val resource = cacheResource(cacheOwner, route) ?: return
        cache.remove(cacheOwner, resource)
    }

    /**
     * Patches the in-memory settings cache entries for ([serverId], [channelId]) after a remote
     * or local channel metadata change (name, description, visibility, visitor visibility) so
     * re-opening settings does not flash stale fields.
     */
    fun applyChannelMetadataUpdated(
        serverId: ServerId,
        channelId: ChannelId,
        name: String? = null,
        description: String? = null,
        updateDescription: Boolean = false,
        channelType: String? = null,
        guestVisible: Boolean? = null,
    ) {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanName = name?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
        val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
        if (cleanName == null && !updateDescription && cleanType == null && guestVisible == null) return
        cache.updateWhere(
            predicate = { owner, resource ->
                owner.serverId == cleanServerId &&
                    resource.serverId == cleanServerId &&
                    resource.channelId == cleanChannelId
            },
            transform = { snapshot ->
                val patched =
                    snapshot.channel.withChannelMetadataPatch(
                        name = cleanName,
                        description = cleanDescription,
                        updateDescription = updateDescription,
                        channelType = cleanType,
                        guestVisible = guestVisible,
                    )
                if (patched === snapshot.channel) snapshot else snapshot.copy(channel = patched)
            },
        )
    }

    /**
     * Patches the in-memory settings cache entries for ([serverId], [channelId]) after a remote
     * or local channel rename so re-opening settings does not flash the old name.
     */
    fun applyChannelRenamed(
        serverId: ServerId,
        channelId: ChannelId,
        name: String,
        description: String? = null,
        updateDescription: Boolean = false,
    ) = applyChannelMetadataUpdated(
        serverId = serverId,
        channelId = channelId,
        name = name,
        description = description,
        updateDescription = updateDescription,
    )

    /**
     * Patches the persisted [ChannelSettingsResourceSpec] offline record for
     * ([accountId], [serverId], [channelId]) after a channel metadata update.
     */
    suspend fun applyChannelMetadataUpdatedOnDisk(
        accountId: String,
        serverId: ServerId,
        channelId: ChannelId,
        name: String? = null,
        description: String? = null,
        updateDescription: Boolean = false,
        channelType: String? = null,
        guestVisible: Boolean? = null,
    ) {
        val resource = stored ?: return
        val cleanAccountId = accountId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanName = name?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
        val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
        if (cleanName == null && !updateDescription && cleanType == null && guestVisible == null) return
        val key = resource.key(cleanAccountId, cleanServerId, cleanChannelId) ?: return
        resource.update(key) { record ->
            val patched =
                record.channel.withChannelMetadataPatch(
                    name = cleanName,
                    description = cleanDescription,
                    updateDescription = updateDescription,
                    channelType = cleanType,
                    guestVisible = guestVisible,
                )
            if (patched === record.channel) record else record.copy(channel = patched)
        }
    }

    /**
     * Patches the persisted [ChannelSettingsResourceSpec] offline record for
     * ([accountId], [serverId], [channelId]) after a channel rename.
     */
    suspend fun applyChannelRenamedOnDisk(
        accountId: String,
        serverId: ServerId,
        channelId: ChannelId,
        name: String,
        description: String? = null,
        updateDescription: Boolean = false,
    ) = applyChannelMetadataUpdatedOnDisk(
        accountId = accountId,
        serverId = serverId,
        channelId = channelId,
        name = name,
        description = description,
        updateDescription = updateDescription,
    )

    private fun cacheResource(
        owner: RaftOwnerScopedCacheOwner,
        route: ChannelSettingsRoute,
    ): ChannelSettingsSnapshotCacheResource? {
        val routeServerId = route.serverId.value.trim()
        val channelId = route.channelId.value.trim().takeIf(String::isNotBlank) ?: return null
        if (owner.serverId != routeServerId) return null
        return ChannelSettingsSnapshotCacheResource(
            serverId = owner.serverId,
            channelId = channelId,
        )
    }

    private fun ChannelSettingsSnapshot.matchesCacheIdentity(
        owner: RaftOwnerScopedCacheOwner,
        resource: ChannelSettingsSnapshotCacheResource,
    ): Boolean =
        owner.serverId == resource.serverId &&
            channel.channelId.value.trim() == resource.channelId &&
            memberSlice.serverId?.trim() == resource.serverId &&
            memberSlice.channelId.trim() == resource.channelId
}

internal data class ChannelSettingsState(
    val status: ChannelSettingsLoadStatus = ChannelSettingsLoadStatus.Loading,
    val channel: HomeChannelRow? = null,
    val sidebarOrder: SettingsServerSidebarOrderSnapshot? = null,
    val canManage: Boolean = false,
    val slackBridge: ChannelSlackBridgeState? = null,
    val memberSlice: SharedServerChannelMembersSlice = SharedServerChannelMembersSlice(channelId = ""),
    val refreshing: Boolean = false,
    val writeActionsEnabled: Boolean = false,
    val actionInFlight: ChannelSettingsAction? = null,
    /**
     * Optimistic toggles (artin: the switches waited for the server): the value a tap asked for
     * while its request runs, shown at once and dropped when the request ends (the result then
     * holds the value, or the failure puts the old one back).
     */
    val pendingMuted: Boolean? = null,
    val pendingPinned: Boolean? = null,
    val pendingVisitorVisible: Boolean? = null,
    /** Refusal code from `PATCH channels/:id { visitorVisible }`, shown inline under the row's description. */
    val visitorVisibleErrorCode: String? = null,
    /** Wire refusal code from `PATCH channels/:id { visitorVisible }`, preserved separately from HTTP fallback codes. */
    val visitorVisibleErrorServerCode: String? = null,
    /** Server refusal sentence for a failed `visitorVisible` request. */
    val visitorVisibleErrorMessage: String? = null,
    /** Server trace id of the refused `visitorVisible` request, shown under the row with a copy action. */
    val visitorVisibleErrorTraceId: String? = null,
    val profileStatus: ChannelProfileUpdateStatus = ChannelProfileUpdateStatus.Idle,
    val profileErrorCode: String? = null,
    /** Wire refusal code for [profileErrorCode] (profile save, Slack Bridge save, or archived-collision unarchive). */
    val profileErrorServerCode: String? = null,
    /** The server's reason for [profileErrorCode] (profile save, Slack Bridge save, or failed Unarchive from the warning). */
    val profileErrorMessage: String? = null,
    /** Server trace id of the failed profile save or archived-collision unarchive request. */
    val profileErrorTraceId: String? = null,
    /**
     * Web EditChannelDialog `archivedCollision` (slock #12614): the rename was refused because an
     * archived channel the user can see holds the name; the form names it with Unarchive / Open Channel.
     */
    val profileCollision: ArchivedNameCollision? = null,
    /** Unarchive from that warning is running. */
    val collisionUnarchiving: Boolean = false,
    val errorCode: String? = null,
    val effect: ChannelSettingsEffect? = null,
    /** The closing action took the channel away from the user (left, deleted, disconnected; an archived channel stays readable). */
    val closedWithAccessLost: Boolean = false,
    /** The action behind [ChannelSettingsEffect.Close]: where the person lands after it ([channelSettingsCloseLanding]). */
    val closedBy: ChannelSettingsAction? = null,
) {
    fun permissions(): ChannelSettingsPermissions =
        channel?.let { channelSettingsPermissions(it, canManage) } ?: ChannelSettingsPermissions()

    fun isPinned(channelId: String): Boolean =
        sidebarOrder?.typedPinnedOrLegacy()?.any {
            it.kind == "channel" && it.id == channelId
        } == true

    /** The mute switch: the pending value of a tap in flight, else the channel's. */
    val displayMuted: Boolean
        get() = pendingMuted ?: (channel?.activityMuted == true)

    /** The pin switch: the pending value of a tap in flight, else the sidebar order's. */
    fun displayPinned(channelId: String): Boolean = pendingPinned ?: isPinned(channelId)

    /** The Visible to visitors switch: the pending value of a tap in flight, else the channel's. */
    val displayVisitorVisible: Boolean
        get() = pendingVisitorVisible ?: (channel?.guestVisible == true)
}

internal sealed interface ChannelSettingsIntent {
    data object Load : ChannelSettingsIntent
    data object Refresh : ChannelSettingsIntent
    data object ToggleMute : ChannelSettingsIntent
    data object TogglePin : ChannelSettingsIntent
    /**
     * Web panel Save: name / description, and with [slackBridge] the Slack channel pick
     * ([ChannelSlackBridgeSelection]); unchanged parts are not sent.
     */
    data class UpdateProfile(
        val name: String,
        val description: String,
        val slackBridge: ChannelSlackBridgeSelection? = null,
    ) : ChannelSettingsIntent
    data object MakePrivate : ChannelSettingsIntent
    data object MakePublic : ChannelSettingsIntent
    data class SetVisitorVisible(val visible: Boolean) : ChannelSettingsIntent
    data object Leave : ChannelSettingsIntent
    data object Unarchive : ChannelSettingsIntent
    data object Archive : ChannelSettingsIntent
    data object Delete : ChannelSettingsIntent
    data object Disconnect : ChannelSettingsIntent
    data object ClearProfileStatus : ChannelSettingsIntent
    /** Web `handleNameChange` / `resetDraft`: a new name (or Cancel) drops the archived-name warning. */
    data object ClearArchivedCollision : ChannelSettingsIntent
    /** The warning's Open Channel: leave for the archived channel, read-only. */
    data object OpenArchivedCollision : ChannelSettingsIntent
    /** The warning's Unarchive (only when the server said the user may): restore it, then leave for it. */
    data object UnarchiveArchivedCollision : ChannelSettingsIntent
    data object ConsumeEffect : ChannelSettingsIntent
}

internal interface ChannelSettingsDataSource {
    suspend fun load(): DataResult<ChannelSettingsSnapshot>
    suspend fun setMuted(muted: Boolean): DataResult<ChannelActivityMuteSettings>
    suspend fun setPinned(pinned: Boolean): DataResult<SettingsServerSidebarOrderSnapshot>
    suspend fun updateProfile(name: String, description: String): DataResult<ChannelProfileUpdateResult>
    suspend fun applySlackBridge(channel: HomeChannelRow, slackChannelId: String?): DataResult<ChannelSlackBridgeState?>
    /** `#587 site 11` (slock `#16506`): re-reads the Slack channel list for the open menu / return / Retry. */
    suspend fun refreshSlackBridge(channel: HomeChannelRow): DataResult<ChannelSlackBridgeState?> =
        DataResult.Content(null)
    suspend fun makePrivate(): DataResult<ChannelUpdateResult>
    suspend fun makePublic(): DataResult<ChannelUpdateResult>
    suspend fun setVisitorVisible(visible: Boolean): DataResult<HomeChannelRow>
    suspend fun leave(): DataResult<Unit>
    suspend fun unarchive(): DataResult<HomeChannelRow>
    /** `POST channels/:id/unarchive` for the archived channel holding a refused name (not this one). */
    suspend fun unarchiveChannel(channelId: ChannelId): DataResult<HomeChannelRow>
    suspend fun archive(): DataResult<Unit>
    suspend fun delete(): DataResult<Unit>
    suspend fun disconnect(): DataResult<Unit>
    suspend fun loadImBridge(): ImBridgeApiResult<ImBridgeChannelState> =
        ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 404, code = "im_bridge_not_configured"))
    suspend fun listImBridgeConversations(provider: String): ImBridgeApiResult<ImBridgeConversationsPage> =
        ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 404, code = "im_bridge_not_configured"))
    suspend fun linkImBridge(request: ImBridgeChannelLinkRequest): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 404, code = "im_bridge_not_configured"))
    suspend fun unlinkImBridge(seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 404, code = "im_bridge_not_configured"))
    suspend fun pauseImBridge(seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 404, code = "im_bridge_not_configured"))
    suspend fun resumeImBridge(seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 404, code = "im_bridge_not_configured"))
}

internal class RealChannelSettingsDataSource(
    private val route: ChannelSettingsRoute,
    private val authStore: RaftAuthSessionStore,
    owner: build.raft.app.data.AuthenticatedRouteOwner,
    gateway: AuthenticatedRouteAuthorityGateway,
    private val channelEntityStore: SharedChannelEntityStore? = null,
    private val logger: (String) -> Unit = {},
) : ChannelSettingsDataSource {
    private val runner = AuthenticatedRouteOperationRunner(owner, gateway)

    override suspend fun load(): DataResult<ChannelSettingsSnapshot> =
        runner.run { receipt, networkClient ->
            val detail =
                RealConversationRepository(
                    sessionStore = authStore,
                    networkClient = networkClient,
                    routeServerIdProvider = { route.serverId.value },
                    warningLogger = { logger("conversation $it") },
                    channelAuthorityStore = null,
                    channelEntityStore = channelEntityStore,
                ).getConversationDetail(route.channelId, DataRequestPriority.Visible)
            val channel = (detail as? DataResult.Content)?.data?.toHomeChannelRow()
                ?: return@run detail.withoutContent()
            if (channel.channelId != route.channelId) {
                return@run DataResult.Error(
                    ScreenError(code = CHANNEL_SETTINGS_IDENTITY_MISMATCH, retryable = false)
                )
            }

            val settingsRepository = settingsRepository(networkClient)
            val sidebar = settingsRepository.getServerSidebarOrder(route.serverId)
            val sidebarOrder = (sidebar as? DataResult.Content)?.data
                ?: return@run sidebar.withoutContent()

            val memberResult = memberRepository(networkClient).getChannelMembers(
                priority = DataRequestPriority.Visible,
                channelId = route.channelId,
            )
            // Unified IM bridges are fetched on demand through `GET /api/channels/:id/im-bridge`
            // only when the channel & server flags allow it (`ChannelImBridgeRowController`),
            // never through the legacy `slack-bridge/provisioning` endpoint.
            DataResult.Content(
                ChannelSettingsSnapshot(
                    channel = channel,
                    sidebarOrder = sidebarOrder,
                    canManage = receipt.canManageSettings,
                    memberSlice = memberResult.toChannelSettingsMemberSlice(route),
                    slackBridge = null,
                )
            )
        }

    override suspend fun setMuted(muted: Boolean): DataResult<ChannelActivityMuteSettings> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).setChannelActivityMuted(route.channelId, muted)
        }

    override suspend fun setPinned(pinned: Boolean): DataResult<SettingsServerSidebarOrderSnapshot> =
        runner.run { _, networkClient ->
            val settingsRepository = settingsRepository(networkClient)
            val currentResult = settingsRepository.getServerSidebarOrder(route.serverId)
            val current = (currentResult as? DataResult.Content)?.data
                ?: return@run currentResult.withoutContent()
            val target = SettingsServerSidebarPinnedItem(kind = "channel", id = route.channelId.value)
            // The value the switch shows, not a flip of the server's: a tap is idempotent.
            val others = current.typedPinnedOrLegacy().filterNot { it == target }
            val nextPinned = if (pinned) others + target else others
            settingsRepository.updateServerSidebarOrder(
                serverId = route.serverId,
                request = SettingsServerSidebarOrderUpdateRequest(pinned = nextPinned),
            )
        }

    override suspend fun updateProfile(
        name: String,
        description: String,
    ): DataResult<ChannelProfileUpdateResult> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).updateChannelProfile(
                ChannelProfileUpdateRequest(route.channelId, name, description)
            )
        }

    override suspend fun makePrivate(): DataResult<ChannelUpdateResult> =
        runner.run { _, networkClient ->
            channelRepository(networkClient)
                .updateChannel(route.channelId, ChannelVisibility.Private)
        }

    override suspend fun applySlackBridge(
        channel: HomeChannelRow,
        slackChannelId: String?,
    ): DataResult<ChannelSlackBridgeState?> =
        runner.run { _, networkClient ->
            SlackBridgeChannelPairingRepository(networkClient, route.serverId)
                .apply(route.channelId, channelSettingsSlackVisibility(channel), slackChannelId)
        }

    override suspend fun refreshSlackBridge(
        channel: HomeChannelRow,
    ): DataResult<ChannelSlackBridgeState?> =
        runner.run { _, networkClient ->
            SlackBridgeChannelPairingRepository(networkClient, route.serverId)
                .refreshState(route.channelId, channelSettingsSlackVisibility(channel))
        }

    override suspend fun makePublic(): DataResult<ChannelUpdateResult> =
        runner.run { _, networkClient ->
            channelRepository(networkClient)
                .updateChannel(route.channelId, ChannelVisibility.Public)
        }

    override suspend fun setVisitorVisible(visible: Boolean): DataResult<HomeChannelRow> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).setChannelVisitorVisible(route.channelId, visible)
        }

    override suspend fun leave(): DataResult<Unit> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).leaveChannel(route.channelId).map { Unit }
        }

    override suspend fun unarchive(): DataResult<HomeChannelRow> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).unarchiveChannel(route.channelId)
        }

    override suspend fun unarchiveChannel(channelId: ChannelId): DataResult<HomeChannelRow> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).unarchiveChannel(channelId)
        }

    override suspend fun archive(): DataResult<Unit> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).archiveChannel(route.channelId).map { Unit }
        }

    override suspend fun delete(): DataResult<Unit> =
        runner.run { _, networkClient ->
            channelRepository(networkClient).deleteChannel(route.channelId).map { Unit }
        }

    override suspend fun disconnect(): DataResult<Unit> =
        runner.run { _, networkClient ->
            build.raft.app.data.RealJointChannelRepository(networkClient) { logger("joint $it") }
                .disconnect(route.channelId, route.serverId)
        }

    override suspend fun loadImBridge(): ImBridgeApiResult<ImBridgeChannelState> =
        runImBridgeCall { client -> client.channelState(route.channelId) }

    override suspend fun listImBridgeConversations(provider: String): ImBridgeApiResult<ImBridgeConversationsPage> =
        runImBridgeCall { client -> client.conversations(route.channelId, provider) }

    override suspend fun linkImBridge(request: ImBridgeChannelLinkRequest): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        runImBridgeCall { client -> client.link(route.channelId, request) }

    override suspend fun unlinkImBridge(seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        runImBridgeCall { client -> client.unlink(route.channelId, seen) }

    override suspend fun pauseImBridge(seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        runImBridgeCall { client -> client.pause(route.channelId, seen) }

    override suspend fun resumeImBridge(seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        runImBridgeCall { client -> client.resume(route.channelId, seen) }

    private suspend fun <T> runImBridgeCall(
        call: suspend (ImBridgeChannelClient) -> ImBridgeApiResult<T>,
    ): ImBridgeApiResult<T> =
        when (val wrapped = runner.run { _, networkClient -> DataResult.Content(call(RealImBridgeChannelClient(networkClient, route.serverId))) }) {
            is DataResult.Content -> wrapped.data
            is DataResult.Error ->
                ImBridgeApiResult.Failure(
                    ImBridgeApiError(
                        httpStatus = if (wrapped.error.code == AUTHENTICATED_ROUTE_AUTHORITY_CHANGED) 401 else 0,
                        code = wrapped.error.code,
                        serverMessage = wrapped.error.serverMessage,
                        traceId = wrapped.error.traceId,
                        retryable = wrapped.error.retryable,
                    )
                )
            is DataResult.NoPermission ->
                ImBridgeApiResult.Failure(
                    ImBridgeApiError(
                        httpStatus = 403,
                        code = wrapped.blocker.code,
                        serverMessage = wrapped.blocker.serverMessage,
                        traceId = wrapped.blocker.traceId,
                        retryable = false,
                    )
                )
            is DataResult.Empty ->
                ImBridgeApiResult.Failure(
                    ImBridgeApiError(
                        httpStatus = 0,
                        code = wrapped.reason.name,
                        retryable = false,
                    )
                )
        }

    private fun channelRepository(networkClient: build.raft.app.data.RaftNetworkClient): RealChannelRepository =
        RealChannelRepository(
            sessionStore = authStore,
            networkClient = networkClient,
            warningLogger = { logger("channel $it") },
            channelAuthorityStore = null,
            channelEntityStore = channelEntityStore,
            routeServerIdProvider = { route.serverId.value },
        )

    private fun memberRepository(networkClient: build.raft.app.data.RaftNetworkClient): RealMemberRepository =
        RealMemberRepository(
            sessionStore = authStore,
            networkClient = networkClient,
            warningLogger = { logger("members_warning $it") },
            logger = { logger("members $it") },
        )

    private fun settingsRepository(networkClient: build.raft.app.data.RaftNetworkClient): RealSettingsRepository =
        RealSettingsRepository(
            sessionStore = authStore,
            networkClient = networkClient,
            logger = { logger("settings $it") },
            warningLogger = { logger("settings_warning $it") },
        )
}

internal class ChannelSettingsStore(
    private val route: ChannelSettingsRoute,
    private val owner: AuthenticatedRouteOwner,
    private val dataSource: ChannelSettingsDataSource,
    private val snapshotCache: ChannelSettingsSnapshotCache,
    initialSharedHandoff: ChannelSettingsSharedHandoff = ChannelSettingsSharedHandoff.Unavailable,
    initialAuthorityAccepted: Boolean,
    private val scope: CoroutineScope,
    private val channelAuthorityStore: SharedChannelAuthorityStore? = null,
    private val onProfileUpdated: ((serverId: ServerId, channelId: ChannelId, name: String, description: String?) -> Unit)? = null,
    private val onChannelMetadataUpdated: ((serverId: ServerId, channelId: ChannelId, channelType: String?, guestVisible: Boolean?) -> Unit)? = null,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    private val initialSnapshot =
        if (initialAuthorityAccepted) {
            when (initialSharedHandoff) {
                is ChannelSettingsSharedHandoff.Accepted ->
                    initialSharedHandoff.snapshot
                        .overlayCanonicalChannelEntity()
                        .takeIf { snapshot -> snapshotCache.put(owner, route, snapshot) }
                ChannelSettingsSharedHandoff.Unavailable ->
                    snapshotCache.get(owner, route)?.overlayCanonicalChannelEntity()
                ChannelSettingsSharedHandoff.Rejected -> null
            }
        } else {
            null
        }
    private val mutableState =
        MutableStateFlow(
            initialSnapshot?.toCachedState()
                ?: ChannelSettingsState(
                    memberSlice =
                        SharedServerChannelMembersSlice(
                            serverId = route.serverId.value,
                            channelId = route.channelId.value,
                        )
                )
        )
    val state: StateFlow<ChannelSettingsState> = mutableState.asStateFlow()

    private var loadGeneration = 0L
    private var actionGeneration = 0L
    private var loadJob: Job? = null
    private var actionJob: Job? = null
    private var authorityObserveJob: Job? = null
    private var channelMetadataObserveJob: Job? = null
    private var imBridgeEnabledProviders: List<String> = emptyList()
    private var imBridgeServerRole: String? = null
    private var imBridgeAuthorityActive: Boolean = initialAuthorityAccepted

    private val imBridgeClient: ImBridgeChannelClient =
        object : ImBridgeChannelClient {
            override suspend fun channelState(channelId: ChannelId): ImBridgeApiResult<ImBridgeChannelState> =
                dataSource.loadImBridge()

            override suspend fun conversations(
                channelId: ChannelId,
                provider: String,
            ): ImBridgeApiResult<ImBridgeConversationsPage> =
                dataSource.listImBridgeConversations(provider)

            override suspend fun link(
                channelId: ChannelId,
                request: ImBridgeChannelLinkRequest,
            ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
                dataSource.linkImBridge(request)

            override suspend fun unlink(
                channelId: ChannelId,
                seen: ImBridgeLinkRef,
            ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
                dataSource.unlinkImBridge(seen)

            override suspend fun pause(
                channelId: ChannelId,
                seen: ImBridgeLinkRef,
            ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
                dataSource.pauseImBridge(seen)

            override suspend fun resume(
                channelId: ChannelId,
                seen: ImBridgeLinkRef,
            ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
                dataSource.resumeImBridge(seen)
        }

    /** Unified IM bridge row read & inline action state machine (`ChannelImBridgeRowController`). */
    val imBridge: ChannelImBridgeRowController = ChannelImBridgeRowController(client = imBridgeClient, scope = scope)

    /**
     * Updates the IM bridge gate (`enabledProviders` from server flags + viewer's server role) and
     * starts, refreshes, or clears `GET /api/channels/:id/im-bridge` accordingly.
     */
    fun updateImBridgeGate(
        enabledProviders: List<String>,
        serverRole: String?,
        authorityAccepted: Boolean = true,
    ) {
        imBridgeEnabledProviders = enabledProviders
        imBridgeServerRole = serverRole
        imBridgeAuthorityActive = authorityAccepted
        syncImBridgeAsk()
    }

    /** Creates a dialog controller backed by this store's authority-checked IM bridge client. */
    fun createImBridgeDialogController(
        dialogScope: CoroutineScope,
        onChanged: () -> Unit = {},
    ): ImBridgeLinkDialogController =
        ImBridgeLinkDialogController(
            client = imBridgeClient,
            channelId = route.channelId,
            scope = dialogScope,
            onChanged = { answer ->
                imBridge.onDialogChanged(answer)
                onChanged()
            },
        )

    private fun syncImBridgeAsk() {
        val current = mutableState.value
        val channel = current.channel
        val readable =
            imBridgeAuthorityActive &&
                current.status != ChannelSettingsLoadStatus.AuthorityRejected &&
                channel != null &&
                channelImBridgeReadable(channel, imBridgeEnabledProviders, imBridgeServerRole)
        imBridge.setAsk(
            channelId = route.channelId,
            enabled = readable,
            readKey = imBridgeEnabledProviders.joinToString(","),
        )
    }

    init {
        if (initialAuthorityAccepted && channelAuthorityStore != null) {
            authorityObserveJob =
                scope.launch {
                    channelAuthorityStore
                        .observe(route.serverId.value, route.channelId.value)
                        .collect { view ->
                            if (view is ChannelViewerAuthorityView.Known) {
                                applyObservedChannelAuthority(view.authority)
                            }
                        }
                }
        }
        if (initialAuthorityAccepted && channelEntityStore != null) {
            channelMetadataObserveJob =
                scope.launch {
                    channelEntityStore.state
                        .map { entityState ->
                            entityState.entityOf(route.serverId.value, route.channelId.value) to
                                entityState.pendingPatchOf(route.serverId.value, route.channelId.value)
                        }
                        .distinctUntilChanged()
                        .collect { (entity, pending) ->
                            applyObservedChannelEntity(entity, pending)
                        }
                }
        }
    }

    private fun applyObservedChannelEntity(
        entity: CanonicalChannelEntity?,
        pending: ChannelPendingPatchOverlay?,
    ) {
        if (entity == null && pending == null) return
        val current = mutableState.value
        if (current.status == ChannelSettingsLoadStatus.AuthorityRejected || current.actionInFlight != null) return
        val channel = current.channel ?: return
        val nextChannel =
            when {
                entity != null -> channel.withCanonicalChannelEntityOverlay(entity)
                pending != null -> channel.withPendingChannelPatchOverlay(pending)
                else -> channel
            }
        if (nextChannel === channel) return
        val next = current.copy(channel = nextChannel)
        mutableState.value = next
        syncImBridgeAsk()
        next.toSnapshotOrNull()?.let { snapshot -> snapshotCache.put(owner, route, snapshot) }
    }

    private fun ChannelSettingsSnapshot.overlayCanonicalChannelEntity(): ChannelSettingsSnapshot {
        val entityState = channelEntityStore?.state?.value ?: return this
        val overlaid = channel.withCanonicalEntityStateOverlay(route.serverId, entityState)
        return if (overlaid === channel) this else copy(channel = overlaid)
    }

    private fun applyObservedChannelAuthority(authority: ChannelViewerAuthority) {
        val current = mutableState.value
        if (current.status == ChannelSettingsLoadStatus.AuthorityRejected) return
        val channel = current.channel ?: return
        val nextChannel =
            if (channel.channelCapabilities == authority.capabilities) {
                channel
            } else {
                channel.copy(channelCapabilities = authority.capabilities)
            }
        val canAdd =
            !channel.archived &&
                !channelSettingsIsAllChannel(channel) &&
                authority.capabilities.addChannelMembers == true
        val nextMemberSlice =
            if (current.memberSlice.canAddMembersKnown && current.memberSlice.canAddMembers == canAdd) {
                current.memberSlice
            } else {
                current.memberSlice.copy(canAddMembersKnown = true, canAddMembers = canAdd)
            }
        if (nextChannel != channel || nextMemberSlice != current.memberSlice) {
            mutableState.value = current.copy(channel = nextChannel, memberSlice = nextMemberSlice)
        }
    }

    // The full snapshot of the last network answer (the stored record omits members and the Slack pick).
    @Volatile
    private var lastFetchedSnapshot: ChannelSettingsSnapshot? = null

    // Stale-while-revalidate over the stored settings: the stored record first, then the network's.
    private val storedSettingsStore: RaftOfflineResourceStore<String, ChannelSettingsRecord>? by lazy {
        snapshotCache.stored?.store { _ ->
            when (val result = runDataSourceCall(dataSource::load)) {
                is DataResult.Content -> {
                    lastFetchedSnapshot = result.data
                    DataResult.Content(result.data.toRecord())
                }
                else -> result.withoutContent()
            }
        }
    }

    private val storedOwner: AuthenticatedRouteOwner? = owner.normalizedOrNull()

    /** The stored settings' key, under the cache's current environment only (never another environment's). */
    private fun storedSettingsKey(): RaftOfflineResourceKey<String>? {
        val normalized = storedOwner ?: return null
        val channelId = route.channelId.value.trim().takeIf { it.isNotEmpty() } ?: return null
        return snapshotCache.stored
            ?.key(normalized.accountId, normalized.serverId, channelId)
            ?.takeIf { it.environmentId == normalized.environmentId }
    }

    private fun storedDetailOwner(): StoredConversationDetailOwner? =
        storedOwner?.let { StoredConversationDetailOwner(it.environmentId, it.accountId, it.serverId) }

    fun dispatch(intent: ChannelSettingsIntent) {
        when (intent) {
            ChannelSettingsIntent.Load -> load(force = false)
            ChannelSettingsIntent.Refresh -> load(force = true)
            ChannelSettingsIntent.ToggleMute -> {
                if (!mutableState.value.writeActionsEnabled) return
                if (mutableState.value.channel == null) return
                val muted = !mutableState.value.displayMuted
                launchAction(ChannelSettingsAction.Mute, optimistic = { copy(pendingMuted = muted) }) {
                    dataSource.setMuted(muted)
                }
            }
            ChannelSettingsIntent.TogglePin -> {
                if (!mutableState.value.writeActionsEnabled) return
                val pinned = !mutableState.value.displayPinned(route.channelId.value)
                launchAction(ChannelSettingsAction.Pin, optimistic = { copy(pendingPinned = pinned) }) {
                    dataSource.setPinned(pinned)
                }
            }
            is ChannelSettingsIntent.UpdateProfile -> updateProfile(intent)
            ChannelSettingsIntent.MakePrivate -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsShowsVisibilityAction(channel, mutableState.value.permissions()) && channelSettingsCanMakePrivate(channel)) {
                    launchAction(ChannelSettingsAction.Visibility, call = dataSource::makePrivate)
                }
            }
            ChannelSettingsIntent.MakePublic -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsShowsVisibilityAction(channel, mutableState.value.permissions()) && channelSettingsCanMakePublic(channel)) {
                    launchAction(ChannelSettingsAction.Visibility, call = dataSource::makePublic)
                }
            }
            is ChannelSettingsIntent.SetVisitorVisible -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsShowsVisitorVisible(channel, mutableState.value.permissions())) {
                    launchAction(
                        ChannelSettingsAction.VisitorVisible,
                        optimistic = {
                            copy(
                                pendingVisitorVisible = intent.visible,
                                visitorVisibleErrorCode = null,
                                visitorVisibleErrorServerCode = null,
                                visitorVisibleErrorMessage = null,
                                visitorVisibleErrorTraceId = null,
                            )
                        },
                    ) {
                        dataSource.setVisitorVisible(intent.visible)
                    }
                }
            }
            ChannelSettingsIntent.Archive -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsShowsArchiveAction(channel, mutableState.value.permissions()) && !channel.archived) {
                    launchAction(ChannelSettingsAction.Archive, call = dataSource::archive)
                }
            }
            ChannelSettingsIntent.Leave -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsCanLeave(channel)) launchAction(ChannelSettingsAction.Leave, call = dataSource::leave)
            }
            ChannelSettingsIntent.Unarchive -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channel.archived && channelSettingsShowsArchiveAction(channel, mutableState.value.permissions())) {
                    launchAction(ChannelSettingsAction.Unarchive, call = dataSource::unarchive)
                }
            }
            ChannelSettingsIntent.Delete -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsCanDelete(channel) && channelSettingsShowsDeleteAction(channel, mutableState.value.permissions())) {
                    launchAction(ChannelSettingsAction.Delete, call = dataSource::delete)
                }
            }
            ChannelSettingsIntent.Disconnect -> {
                if (!mutableState.value.writeActionsEnabled) return
                val channel = mutableState.value.channel ?: return
                if (channelSettingsCanDisconnect(channel) && channelSettingsShowsDeleteAction(channel, mutableState.value.permissions())) {
                    launchAction(ChannelSettingsAction.Disconnect, call = dataSource::disconnect)
                }
            }
            ChannelSettingsIntent.ClearProfileStatus ->
                mutableState.value =
                    mutableState.value.copy(
                        profileStatus = ChannelProfileUpdateStatus.Idle,
                        profileErrorCode = null,
                        profileErrorServerCode = null,
                        profileErrorMessage = null,
                        profileErrorTraceId = null,
                    )
            ChannelSettingsIntent.ClearArchivedCollision ->
                if (mutableState.value.profileCollision != null && !mutableState.value.collisionUnarchiving) {
                    mutableState.value = mutableState.value.copy(profileCollision = null)
                }
            ChannelSettingsIntent.OpenArchivedCollision -> {
                val current = mutableState.value
                val collision = current.profileCollision ?: return
                if (current.collisionUnarchiving) return
                mutableState.value =
                    current.copy(
                        profileCollision = null,
                        effect = ChannelSettingsEffect.OpenChannel(collision.toThreadLaunchConversationIdentity(), unarchived = false),
                    )
            }
            ChannelSettingsIntent.UnarchiveArchivedCollision -> unarchiveCollision()
            ChannelSettingsIntent.ConsumeEffect ->
                mutableState.value = mutableState.value.copy(effect = null)
        }
    }

    /**
     * `#587 site 11` (slock `#16506`): refreshes the Slack channel list when the menu opens, the
     * user returns to the app, or taps Retry. Skips while another action is running and drops any
     * answer that lands after a reload or mutation started, updating only [ChannelSettingsState.slackBridge].
     */
    suspend fun refreshSlackBridge(): ChannelSlackBridgeReadOutcome {
        val current = mutableState.value
        val channel = current.channel ?: return ChannelSlackBridgeReadOutcome.Skipped
        if (
            current.status != ChannelSettingsLoadStatus.Content ||
            current.actionInFlight != null ||
            current.collisionUnarchiving
        ) {
            return ChannelSlackBridgeReadOutcome.Skipped
        }
        val requestActionGeneration = actionGeneration
        val requestLoadGeneration = loadGeneration
        val result = runDataSourceCall { dataSource.refreshSlackBridge(channel) }
        val latest = mutableState.value
        if (
            requestActionGeneration != actionGeneration ||
            requestLoadGeneration != loadGeneration ||
            latest.status != ChannelSettingsLoadStatus.Content ||
            latest.actionInFlight != null ||
            latest.collisionUnarchiving
        ) {
            return ChannelSlackBridgeReadOutcome.Skipped
        }
        return when (result) {
            is DataResult.Content -> {
                val next = latest.copy(slackBridge = result.data)
                mutableState.value = next
                next.toSnapshotOrNull()?.let { snapshot -> snapshotCache.put(owner, route, snapshot) }
                ChannelSlackBridgeReadOutcome.Success
            }
            is DataResult.Error,
            is DataResult.NoPermission,
            is DataResult.Empty -> ChannelSlackBridgeReadOutcome.Failed
        }
    }

    fun invalidateAuthority() {
        loadGeneration += 1L
        actionGeneration += 1L
        imBridgeAuthorityActive = false
        imBridge.clear()
        loadJob?.cancel()
        actionJob?.cancel()
        authorityObserveJob?.cancel()
        channelMetadataObserveJob?.cancel()
        loadJob = null
        actionJob = null
        authorityObserveJob = null
        channelMetadataObserveJob = null
        snapshotCache.remove(owner, route)
        mutableState.value =
            ChannelSettingsState(
                status = ChannelSettingsLoadStatus.AuthorityRejected,
                memberSlice =
                    SharedServerChannelMembersSlice(
                        serverId = route.serverId.value,
                        channelId = route.channelId.value,
                        status = SharedServerMembersLoadStatus.Error,
                        errorCode = AUTHENTICATED_ROUTE_AUTHORITY_CHANGED,
                    ),
                errorCode = AUTHENTICATED_ROUTE_AUTHORITY_CHANGED,
            )
    }

    private fun load(force: Boolean) {
        if (mutableState.value.actionInFlight != null) return
        if (!force && (loadJob?.isActive == true || mutableState.value.status == ChannelSettingsLoadStatus.Content)) {
            return
        }
        loadJob?.cancel()
        loadGeneration += 1L
        val requestGeneration = loadGeneration
        val previous = mutableState.value
        mutableState.value =
            if (previous.channel == null) {
                previous.copy(
                    status = ChannelSettingsLoadStatus.Loading,
                    refreshing = false,
                    errorCode = null,
                )
            } else {
                previous.copy(refreshing = true, errorCode = null)
            }
        val storedKey = storedSettingsKey()
        val storedStore = storedSettingsStore
        loadJob =
            scope.launch {
                if (storedKey == null || storedStore == null) {
                    val result = runDataSourceCall(dataSource::load)
                    if (requestGeneration != loadGeneration) return@launch
                    applyLoadResult(result)
                    return@launch
                }
                storedStore.revalidate(storedKey).collect { emission ->
                    if (requestGeneration != loadGeneration) return@collect
                    when (emission) {
                        // Cold / offline open: the stored settings, read-only, while the network answers.
                        is RaftOfflineEmission.StandIn ->
                            if (mutableState.value.channel == null && emission.value.channel.channelId == route.channelId) {
                                mutableState.value = emission.value.toStandInState()
                            }
                        is RaftOfflineEmission.Fresh -> {
                            val fetched = lastFetchedSnapshot?.takeIf { it.toRecord() == emission.value }
                            applyLoadResult(DataResult.Content(fetched ?: emission.value.toSnapshot()))
                        }
                        is RaftOfflineEmission.Failed -> {
                            val result = emission.result.withoutContent<ChannelSettingsRecord, ChannelSettingsSnapshot>()
                            // Gone / not this channel: the stored copy goes too (lost access: the layer drops it).
                            val gone =
                                result is DataResult.Empty ||
                                    (result is DataResult.Error && result.error.code == CHANNEL_SETTINGS_IDENTITY_MISMATCH)
                            if (gone) snapshotCache.stored?.remove(storedKey)
                            applyLoadResult(result)
                        }
                    }
                }
            }
    }

    private fun applyLoadResult(result: DataResult<ChannelSettingsSnapshot>) {
        val previous = mutableState.value
                mutableState.value =
                    when (result) {
                        is DataResult.Content -> {
                            val storedCapabilities =
                                channelAuthorityStore
                                    ?.authorityOf(route.serverId.value, route.channelId.value)
                                    ?.capabilities
                            val resolvedSnapshot =
                                (
                                    if (storedCapabilities != null && result.data.channel.channelCapabilities != storedCapabilities) {
                                        result.data.copy(
                                            channel = result.data.channel.copy(channelCapabilities = storedCapabilities),
                                        )
                                    } else {
                                        result.data
                                    }
                                ).overlayCanonicalChannelEntity()
                            if (snapshotCache.put(owner, route, resolvedSnapshot)) {
                                resolvedSnapshot.toResolvedState()
                            } else {
                                terminalReadFailureState(CHANNEL_SETTINGS_IDENTITY_MISMATCH)
                            }
                        }
                        is DataResult.Error ->
                            if (result.error.code == AUTHENTICATED_ROUTE_AUTHORITY_CHANGED) {
                                snapshotCache.remove(owner, route)
                                authorityRejectedState()
                            } else if (result.error.code == CHANNEL_SETTINGS_IDENTITY_MISMATCH) {
                                snapshotCache.remove(owner, route)
                                terminalReadFailureState(result.error.code)
                            } else if (previous.channel != null) {
                                previous.copy(refreshing = false, errorCode = result.error.code)
                            } else {
                                previous.copy(
                                    status = ChannelSettingsLoadStatus.Error,
                                    refreshing = false,
                                    errorCode = result.error.code,
                                )
                            }
                        is DataResult.NoPermission -> {
                            snapshotCache.remove(owner, route)
                            terminalReadFailureState(result.blocker.code)
                        }
                        is DataResult.Empty -> {
                            snapshotCache.remove(owner, route)
                            terminalReadFailureState(result.reason.name)
                        }
                    }
        syncImBridgeAsk()
    }

    private fun ChannelSettingsSnapshot.toRecord(): ChannelSettingsRecord =
        ChannelSettingsRecord(
            channel = channel,
            sidebarOrder = sidebarOrder,
            canManage = canManage,
        )

    /** The stored record as the page's snapshot; members and the Slack pick stay what the page holds. */
    private fun ChannelSettingsRecord.toSnapshot(): ChannelSettingsSnapshot =
        ChannelSettingsSnapshot(
            channel = channel,
            sidebarOrder = sidebarOrder,
            canManage = canManage,
            memberSlice = mutableState.value.memberSlice,
            slackBridge = mutableState.value.slackBridge,
        )

    private fun ChannelSettingsRecord.toStandInState(): ChannelSettingsState {
        val overlaidChannel =
            channelEntityStore?.state?.value?.let { entityState ->
                channel.withCanonicalEntityStateOverlay(route.serverId, entityState)
            } ?: channel
        return mutableState.value.copy(
            status = ChannelSettingsLoadStatus.Content,
            channel = overlaidChannel,
            sidebarOrder = sidebarOrder,
            canManage = canManage,
            refreshing = true,
            writeActionsEnabled = false,
            errorCode = null,
        )
    }

    private fun ChannelSettingsSnapshot.toCachedState(): ChannelSettingsState =
        ChannelSettingsState(
            status = ChannelSettingsLoadStatus.Content,
            channel = channel,
            sidebarOrder = sidebarOrder,
            canManage = canManage,
            slackBridge = slackBridge,
            memberSlice = memberSlice,
            writeActionsEnabled = false,
        )

    private fun ChannelSettingsSnapshot.toResolvedState(): ChannelSettingsState =
        ChannelSettingsState(
            status = ChannelSettingsLoadStatus.Content,
            channel = channel,
            sidebarOrder = sidebarOrder,
            canManage = canManage,
            slackBridge = slackBridge,
            memberSlice = memberSlice,
            writeActionsEnabled = true,
        )

    private fun terminalReadFailureState(code: String): ChannelSettingsState =
        ChannelSettingsState(
            status = ChannelSettingsLoadStatus.Error,
            memberSlice =
                SharedServerChannelMembersSlice(
                    serverId = route.serverId.value,
                    channelId = route.channelId.value,
                    status = SharedServerMembersLoadStatus.Error,
                    errorCode = code,
                ),
            errorCode = code,
        )

    private fun updateProfile(intent: ChannelSettingsIntent.UpdateProfile) {
        if (
            mutableState.value.status != ChannelSettingsLoadStatus.Content ||
            !mutableState.value.writeActionsEnabled ||
            mutableState.value.actionInFlight != null ||
            // An Unarchive from the archived-name warning is running: it leaves settings when done.
            mutableState.value.collisionUnarchiving
        ) {
            return
        }
        mutableState.value =
            mutableState.value.copy(
                actionInFlight = ChannelSettingsAction.Profile,
                profileStatus = ChannelProfileUpdateStatus.InFlight,
                profileErrorCode = null,
                profileErrorServerCode = null,
                profileErrorMessage = null,
                profileErrorTraceId = null,
                // Web `saveChanges`: a new Save drops the last warning.
                profileCollision = null,
                effect = null,
            )
        val channel = mutableState.value.channel
        val profileChanged =
            channel == null ||
                intent.name.trim() != channel.name.removePrefix("#").trim() ||
                intent.description.trim() != channel.subtitle.orEmpty().trim()
        val bridge = intent.slackBridge?.takeIf { mutableState.value.slackBridge != null && channel != null }
        partialProfile = null
        launchMutation<ChannelSettingsSaveResult>(ChannelSettingsAction.Profile) {
            val profile =
                if (profileChanged) {
                    when (val result = dataSource.updateProfile(intent.name, intent.description)) {
                        is DataResult.Content -> result.data
                        else -> return@launchMutation result.withoutContent<ChannelProfileUpdateResult, ChannelSettingsSaveResult>()
                    }
                } else {
                    ChannelProfileUpdateResult(route.channelId, channel!!.name, channel.subtitle)
                }
            if (bridge == null) {
                DataResult.Content(ChannelSettingsSaveResult(profile, slackBridge = null, slackBridgeApplied = false))
            } else {
                when (val applied = dataSource.applySlackBridge(channel!!, bridge.slackChannelId)) {
                    is DataResult.Content ->
                        DataResult.Content(ChannelSettingsSaveResult(profile, applied.data, slackBridgeApplied = true))
                    else -> {
                        partialProfile = profile.takeIf { profileChanged }
                        DataResult.Error(
                            ScreenError(
                                code = CHANNEL_SETTINGS_SLACK_BRIDGE_PARTIAL_FAILURE,
                                retryable = true,
                                serverMessage = applied.scrubbedServerRefusalReasonOrNull(),
                                serverCode = applied.wrappedFailureServerCodeOrNull(),
                                traceId = applied.failureTraceIdOrNull(),
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * Web ArchivedNameCollisionBanner `handleUnarchive`: restore the archived channel holding the
     * name, then leave settings for it; a refusal shows in the form (the server's reason, or "Failed
     * to unarchive channel") and the warning stays.
     */
    private fun unarchiveCollision() {
        val current = mutableState.value
        val collision = current.profileCollision ?: return
        if (!collision.canUnarchive || current.collisionUnarchiving || !current.writeActionsEnabled || current.actionInFlight != null) return
        mutableState.value =
            current.copy(
                collisionUnarchiving = true,
                profileStatus = ChannelProfileUpdateStatus.Idle,
                profileErrorCode = null,
                profileErrorServerCode = null,
                profileErrorMessage = null,
                profileErrorTraceId = null,
            )
        val requestGeneration = actionGeneration
        scope.launch {
            val result = runDataSourceCall { dataSource.unarchiveChannel(collision.archivedChannelId) }
            if (requestGeneration != actionGeneration) {
                // Overtaken (another change, or the authority went): only the busy mark goes.
                if (mutableState.value.collisionUnarchiving) {
                    mutableState.value = mutableState.value.copy(collisionUnarchiving = false)
                }
                return@launch
            }
            val latest = mutableState.value
            mutableState.value =
                when (result) {
                    is DataResult.Content ->
                        latest.copy(
                            collisionUnarchiving = false,
                            profileCollision = null,
                            effect = ChannelSettingsEffect.OpenChannel(result.data.toThreadLaunchConversationIdentity(), unarchived = true),
                        )
                    else -> {
                        latest.copy(
                            collisionUnarchiving = false,
                            profileStatus = ChannelProfileUpdateStatus.Failed,
                            profileErrorCode = CHANNEL_SETTINGS_ARCHIVED_UNARCHIVE_FAILED,
                            profileErrorServerCode = result.wrappedFailureServerCodeOrNull(),
                            profileErrorMessage = result.scrubbedServerRefusalReasonOrNull(),
                            profileErrorTraceId = result.failureTraceIdOrNull(),
                        )
                    }
                }
        }
    }

    /** The profile Save did write when its Slack Bridge step failed afterwards. */
    private var partialProfile: ChannelProfileUpdateResult? = null

    private fun <T> launchAction(
        action: ChannelSettingsAction,
        optimistic: ChannelSettingsState.() -> ChannelSettingsState = { this },
        call: suspend () -> DataResult<T>,
    ) {
        if (
            mutableState.value.status != ChannelSettingsLoadStatus.Content ||
            !mutableState.value.writeActionsEnabled ||
            mutableState.value.actionInFlight != null ||
            // An Unarchive from the archived-name warning is running: it leaves settings when done.
            mutableState.value.collisionUnarchiving
        ) {
            return
        }
        mutableState.value = mutableState.value.copy(actionInFlight = action, effect = null).optimistic()
        launchMutation(action, call)
    }

    private fun <T> launchMutation(
        action: ChannelSettingsAction,
        call: suspend () -> DataResult<T>,
    ) {
        loadGeneration += 1L
        loadJob?.cancel()
        loadJob = null
        actionJob?.cancel()
        actionGeneration += 1L
        val requestGeneration = actionGeneration
        actionJob =
            scope.launch {
                val result = runDataSourceCall(call)
                if (requestGeneration != actionGeneration) return@launch
                when (result) {
                    is DataResult.Content -> applyMutationSuccess(action, result.data)
                    is DataResult.Error ->
                        applyMutationFailure(
                            action,
                            result.error.code,
                            result.error.serverMessage,
                            traceId = result.error.traceId,
                            serverCode = result.error.serverCode,
                            // Web EditChannelDialog: a rename onto an archived channel's name names it.
                            collision =
                                result.error
                                    .takeIf { action == ChannelSettingsAction.Profile }
                                    ?.archivedNameCollisionOrNull(RENAME_CHANNEL_ARCHIVED_TYPES),
                        )
                    is DataResult.NoPermission ->
                        applyMutationFailure(
                            action,
                            result.blocker.code,
                            result.blocker.serverMessage,
                            traceId = result.blocker.traceId,
                            serverCode = result.blocker.serverCode,
                        )
                    is DataResult.Empty -> applyMutationFailure(action, result.reason.name)
                }
            }
    }

    private fun applyMutationSuccess(action: ChannelSettingsAction, value: Any?) {
        val current = mutableState.value
        val next =
            when (action) {
                ChannelSettingsAction.Mute -> {
                    val settings = value as ChannelActivityMuteSettings
                    current.copy(
                        channel =
                            current.channel?.copy(
                                activityNotificationPreference = settings.activityNotificationPreference
                            ),
                        actionInFlight = null,
                        pendingMuted = null,
                        effect = ChannelSettingsEffect.Updated(action),
                    )
                }
                ChannelSettingsAction.Pin ->
                    current.copy(
                        sidebarOrder = value as SettingsServerSidebarOrderSnapshot,
                        actionInFlight = null,
                        pendingPinned = null,
                        effect = ChannelSettingsEffect.Updated(action),
                    )
                ChannelSettingsAction.Profile -> {
                    val saved = value as ChannelSettingsSaveResult
                    val profile = saved.profile
                    current.copy(
                        channel =
                            current.channel?.copy(
                                name = profile.name,
                                subtitle = profile.description,
                            ),
                        slackBridge = if (saved.slackBridgeApplied) saved.slackBridge else current.slackBridge,
                        actionInFlight = null,
                        profileStatus = ChannelProfileUpdateStatus.Succeeded,
                        profileErrorCode = null,
                        profileErrorServerCode = null,
                        profileErrorMessage = null,
                        profileErrorTraceId = null,
                        effect = ChannelSettingsEffect.ProfileSaved,
                    )
                }
                ChannelSettingsAction.Visibility -> {
                    val updated = value as? ChannelUpdateResult
                    val updatedGuestVisible = updated?.guestVisible
                    current.copy(
                        channel =
                            current.channel?.let { channel ->
                                val nextType =
                                    updated?.channelType.normalizedNonDmChannelTypeOrNull()
                                        ?: if (channelSettingsIsPrivate(channel)) "channel" else "private"
                                channel.copy(
                                    channelType = nextType,
                                    // Server clears guestVisible when a non-#all channel becomes private (slock channelService.ts).
                                    guestVisible =
                                        when {
                                            updatedGuestVisible != null -> updatedGuestVisible
                                            nextType == "private" && !channelSettingsIsAllChannel(channel) -> false
                                            else -> channel.guestVisible
                                        },
                                )
                            },
                        actionInFlight = null,
                        effect = ChannelSettingsEffect.Updated(action),
                    )
                }
                ChannelSettingsAction.VisitorVisible -> {
                    val updated = value as HomeChannelRow
                    current.copy(
                        // PATCH /channels/:id does not re-attach channelCapabilities; keep them and update the flag.
                        channel = current.channel?.copy(guestVisible = updated.guestVisible),
                        actionInFlight = null,
                        pendingVisitorVisible = null,
                        visitorVisibleErrorCode = null,
                        visitorVisibleErrorServerCode = null,
                        visitorVisibleErrorMessage = null,
                        visitorVisibleErrorTraceId = null,
                        effect = ChannelSettingsEffect.Updated(action),
                    )
                }
                ChannelSettingsAction.Delete,
                ChannelSettingsAction.Disconnect,
                ChannelSettingsAction.Leave ->
                    current.copy(
                        actionInFlight = null,
                        effect = ChannelSettingsEffect.Close,
                        closedWithAccessLost = true,
                        closedBy = action,
                    )
                // An archived channel is still readable (web keeps it), so its rows stay.
                ChannelSettingsAction.Archive,
                ChannelSettingsAction.Unarchive ->
                    current.copy(actionInFlight = null, effect = ChannelSettingsEffect.Close, closedBy = action)
            }
        mutableState.value = next
        syncImBridgeAsk()
        if (next.effect == ChannelSettingsEffect.Close) {
            snapshotCache.remove(owner, route)
        } else {
            next.toSnapshotOrNull()?.let { snapshot -> snapshotCache.put(owner, route, snapshot) }
        }
        writeThroughStored(action, next)
        if (action == ChannelSettingsAction.Profile) {
            next.channel?.let { updated ->
                channelEntityStore?.applyPatch(
                    serverId = route.serverId,
                    channelId = route.channelId,
                    patch =
                        ChannelEntityPatch(
                            name = updated.name.removePrefix("#"),
                            description = updated.subtitle,
                            updateDescription = true,
                        ),
                )
                onProfileUpdated?.invoke(route.serverId, route.channelId, updated.name.removePrefix("#"), updated.subtitle)
            }
        } else if (action == ChannelSettingsAction.Visibility || action == ChannelSettingsAction.VisitorVisible) {
            next.channel?.let { updated ->
                channelEntityStore?.applyPatch(
                    serverId = route.serverId,
                    channelId = route.channelId,
                    patch =
                        ChannelEntityPatch(
                            channelType = updated.channelType,
                            visitorVisible = updated.guestVisible,
                        ),
                )
                onChannelMetadataUpdated?.invoke(route.serverId, route.channelId, updated.channelType, updated.guestVisible)
            }
        } else if (action == ChannelSettingsAction.Archive) {
            channelEntityStore?.applyPatch(
                serverId = route.serverId,
                channelId = route.channelId,
                patch = ChannelEntityPatch(archived = true),
            )
        } else if (action == ChannelSettingsAction.Unarchive) {
            channelEntityStore?.applyPatch(
                serverId = route.serverId,
                channelId = route.channelId,
                patch = ChannelEntityPatch(archived = false),
            )
        } else if (action == ChannelSettingsAction.Leave) {
            channelEntityStore?.applyPatch(
                serverId = route.serverId,
                channelId = route.channelId,
                patch = ChannelEntityPatch(joined = false),
            )
        } else if (action == ChannelSettingsAction.Delete || action == ChannelSettingsAction.Disconnect) {
            channelEntityStore?.removeChannel(route.serverId, route.channelId)
        }
    }

    /**
     * Write-through of a confirmed change (the server answered) to the stored settings and the header's stored
     * channel detail; a failed change never gets here. Runs to completion even when the page closes (Close).
     */
    private fun writeThroughStored(action: ChannelSettingsAction, next: ChannelSettingsState) {
        val storedKey = storedSettingsKey()
        val detailOwner = storedDetailOwner()
        val stored = snapshotCache.stored
        val details = snapshotCache.storedDetails
        val channelId = route.channelId.value.trim()
        val record = next.toSnapshotOrNull()?.toRecord()
        val closed = next.effect == ChannelSettingsEffect.Close
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                if (stored != null && storedKey != null) {
                    if (closed || record == null) stored.remove(storedKey) else stored.update(storedKey) { record }
                }
                if (details != null && detailOwner != null) {
                    if (next.closedWithAccessLost) {
                        details.remove(detailOwner, channelId)
                    } else {
                        next.channel?.let { channel ->
                            details.update(detailOwner, channelId) { detail -> detail.withConfirmedSettings(action, channel) }
                        }
                    }
                }
            }
        }
    }

    private fun ChannelSettingsState.toSnapshotOrNull(): ChannelSettingsSnapshot? {
        val currentChannel = channel ?: return null
        val currentSidebarOrder = sidebarOrder ?: return null
        return ChannelSettingsSnapshot(
            channel = currentChannel,
            sidebarOrder = currentSidebarOrder,
            canManage = canManage,
            memberSlice = memberSlice,
            slackBridge = slackBridge,
        )
    }

    private fun applyMutationFailure(
        action: ChannelSettingsAction,
        code: String,
        serverMessage: String? = null,
        traceId: String? = null,
        serverCode: String? = null,
        collision: ArchivedNameCollision? = null,
    ) {
        if (code == AUTHENTICATED_ROUTE_AUTHORITY_CHANGED) {
            snapshotCache.remove(owner, route)
            mutableState.value = authorityRejectedState()
            return
        }
        // Web: "The channel was saved, but its Slack bridge was not enabled" — keep the saved name.
        val saved = partialProfile.takeIf { action == ChannelSettingsAction.Profile }
        partialProfile = null
        val isProfile = action == ChannelSettingsAction.Profile
        val isVisitorVisible = action == ChannelSettingsAction.VisitorVisible
        mutableState.value =
            mutableState.value.copy(
                channel =
                    saved?.let { profile ->
                        mutableState.value.channel?.copy(name = profile.name, subtitle = profile.description)
                    } ?: mutableState.value.channel,
                actionInFlight = null,
                // A failed toggle shows its old value again.
                pendingMuted = null,
                pendingPinned = null,
                pendingVisitorVisible = null,
                visitorVisibleErrorCode =
                    if (isVisitorVisible) code else mutableState.value.visitorVisibleErrorCode,
                visitorVisibleErrorServerCode =
                    if (isVisitorVisible) serverCode else mutableState.value.visitorVisibleErrorServerCode,
                visitorVisibleErrorMessage =
                    if (isVisitorVisible) serverMessage else mutableState.value.visitorVisibleErrorMessage,
                visitorVisibleErrorTraceId =
                    if (isVisitorVisible) traceId else mutableState.value.visitorVisibleErrorTraceId,
                profileStatus =
                    if (isProfile) {
                        ChannelProfileUpdateStatus.Failed
                    } else {
                        mutableState.value.profileStatus
                    },
                profileErrorCode = if (isProfile) code else mutableState.value.profileErrorCode,
                profileErrorServerCode = if (isProfile) serverCode else mutableState.value.profileErrorServerCode,
                profileErrorMessage = if (isProfile) serverMessage else mutableState.value.profileErrorMessage,
                profileErrorTraceId = if (isProfile) traceId else mutableState.value.profileErrorTraceId,
                profileCollision = collision ?: mutableState.value.profileCollision,
                effect = ChannelSettingsEffect.Failure(action, code, serverMessage, traceId, serverCode),
            )
        // The profile part was confirmed (only the Slack Bridge step failed): it writes through.
        if (saved != null) {
            writeThroughStored(ChannelSettingsAction.Profile, mutableState.value)
            onProfileUpdated?.invoke(route.serverId, route.channelId, saved.name.removePrefix("#"), saved.description)
        }
    }

    private fun authorityRejectedState(): ChannelSettingsState =
        ChannelSettingsState(
            status = ChannelSettingsLoadStatus.AuthorityRejected,
            memberSlice =
                SharedServerChannelMembersSlice(
                    serverId = route.serverId.value,
                    channelId = route.channelId.value,
                    status = SharedServerMembersLoadStatus.Error,
                    errorCode = AUTHENTICATED_ROUTE_AUTHORITY_CHANGED,
                ),
            errorCode = AUTHENTICATED_ROUTE_AUTHORITY_CHANGED,
        )

    fun clear() {
        loadGeneration += 1L
        actionGeneration += 1L
        imBridge.clear()
        loadJob?.cancel()
        actionJob?.cancel()
        authorityObserveJob?.cancel()
        channelMetadataObserveJob?.cancel()
        loadJob = null
        actionJob = null
        authorityObserveJob = null
        channelMetadataObserveJob = null
    }
}

private suspend fun <T> runDataSourceCall(call: suspend () -> DataResult<T>): DataResult<T> =
    try {
        call()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        DataResult.Error(ScreenError(code = "channel_settings_network", retryable = true, traceId = null))
    }

private fun DataResult<*>.scrubbedServerRefusalReasonOrNull(): String? {
    val presentation =
        when (this) {
            is DataResult.Error -> error.errorPresentation()
            is DataResult.NoPermission -> blocker.errorPresentation()
            is DataResult.Content,
            is DataResult.Empty -> return null
        }
    return if (presentation.rawServerMessagePriority == RawServerMessagePriority.ServerMessageFirst) {
        usableServerRefusalMessage(presentation.rawServerMessage)
    } else {
        null
    }
}

/**
 * Preserves Tier 1 infrastructure classification when [ChannelSettingsStore] wraps an underlying
 * failure into a synthetic `profileErrorCode` (`slack_bridge_partial_failure` or
 * `archived_unarchive_failed`) so `EdgeBlocked`, `SessionExpired`, `ServerUnavailable`, and
 * transport failures still resolve to their localized copy even when the wire response had no JSON `code`.
 */
private fun DataResult<*>.wrappedFailureServerCodeOrNull(): String? {
    val presentation =
        when (this) {
            is DataResult.Error -> error.errorPresentation()
            is DataResult.NoPermission -> blocker.errorPresentation()
            is DataResult.Content,
            is DataResult.Empty -> return null
        }
    return when (presentation.key) {
        ErrorPresentationKey.EdgeBlocked -> "edge_blocked"
        ErrorPresentationKey.SessionExpired -> "auth_required"
        ErrorPresentationKey.ServerUnavailable -> "server_unavailable"
        ErrorPresentationKey.ServerUnreachable -> "server_unreachable"
        ErrorPresentationKey.RequestTimedOut -> "network_timeout"
        ErrorPresentationKey.NetworkConnectionFailed -> "network_unavailable"
        ErrorPresentationKey.ResponseUnreadable -> "network_parse_failed"
        ErrorPresentationKey.ServerVersionIncompatible -> "server_version_incompatible"
        else -> failureServerCodeOrNull()
    }
}

private fun DataResult<build.raft.app.data.ChannelMemberSnapshot>.toChannelSettingsMemberSlice(
    route: ChannelSettingsRoute,
): SharedServerChannelMembersSlice =
    when (this) {
        is DataResult.Content ->
            SharedServerChannelMembersSlice(
                serverId = route.serverId.value,
                channelId = route.channelId.value,
                members = data.members,
                externalMembers = data.externalMembers,
                canAddMembers = data.canAddMembers,
                status = SharedServerMembersLoadStatus.Loaded,
            )
        is DataResult.Empty ->
            SharedServerChannelMembersSlice(
                serverId = route.serverId.value,
                channelId = route.channelId.value,
                status = SharedServerMembersLoadStatus.Loaded,
            )
        is DataResult.Error ->
            SharedServerChannelMembersSlice(
                serverId = route.serverId.value,
                channelId = route.channelId.value,
                status = SharedServerMembersLoadStatus.Error,
                errorCode = error.code,
            )
        is DataResult.NoPermission ->
            SharedServerChannelMembersSlice(
                serverId = route.serverId.value,
                channelId = route.channelId.value,
                status = SharedServerMembersLoadStatus.Error,
                errorCode = blocker.code,
            )
    }

private fun <T, R> DataResult<T>.withoutContent(): DataResult<R> =
    when (this) {
        is DataResult.Content -> error("Expected a non-content result")
        is DataResult.Empty -> this
        is DataResult.Error -> this
        is DataResult.NoPermission -> this
    }

private fun HomeChannelRow.withCanonicalEntityStateOverlay(
    serverId: ServerId,
    entityState: ChannelEntityStoreState,
): HomeChannelRow {
    val entity = entityState.entityOf(serverId.value, channelId.value)
    if (entity != null) {
        return withCanonicalChannelEntityOverlay(entity)
    }
    val pending = entityState.pendingPatchOf(serverId.value, channelId.value)
    return if (pending != null) withPendingChannelPatchOverlay(pending) else this
}

private fun HomeChannelRow.withCanonicalChannelEntityOverlay(entity: CanonicalChannelEntity): HomeChannelRow {
    val nextName =
        if (name.trim().removePrefix("#").trim() == entity.name) name else entity.name
    val nextSubtitle =
        if (subtitle?.trim()?.takeIf { it.isNotEmpty() } == entity.description) subtitle else entity.description
    val normalizedRowType =
        channelType.normalizedNonDmChannelTypeOrNull()
            ?: if (kind == ConversationKind.Joint) "joint" else "channel"
    val nextType = if (normalizedRowType == entity.channelType) channelType else entity.channelType
    val nextKind = entity.conversationKind
    val nextGuestVisible = entity.visitorVisible
    val nextArchived = entity.archived
    val nextHasExternalRelation = entity.hasExternalRelation
    val nextBridgeProvider =
        if (bridgeProvider?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } == entity.bridgeProvider) {
            bridgeProvider
        } else {
            entity.bridgeProvider
        }
    val nextBridgeSyncProblem = entity.bridgeSyncProblem
    val nextBridgeSyncReason = entity.bridgeSyncReason
    val nextHasAnnouncement = entity.hasAnnouncement
    val nextJointChannelId = entity.jointChannelId
    val nextJointRole = entity.jointRole
    val nextJointPeerServerId = entity.jointPeerServerId
    val nextJointPeerServerName = entity.jointPeerServerName
    val nextJointPeerServerSlug = entity.jointPeerServerSlug
    val nextJointPeerStatus = entity.jointPeerStatus
    val nextJointServers = entity.jointServers
    val nextActiveJointServerIds = entity.activeJointServerIds
    val nextJointBillingLocked = entity.jointBillingLocked
    val nextJointOverLimitGraceEndsAt = entity.jointOverLimitGraceEndsAt
    val nextExternalFreezeAt = entity.externalFreezeAt
    val nextLoungeAgentId = entity.loungeAgentId ?: loungeAgentId
    val nextMemberCount = entity.memberCount ?: memberCount
    val nextJoined = entity.joined ?: joined
    if (
        nextName == name &&
        nextSubtitle == subtitle &&
        nextType == channelType &&
        nextKind == kind &&
        nextGuestVisible == guestVisible &&
        nextArchived == archived &&
        nextHasExternalRelation == hasExternalRelation &&
        nextBridgeProvider == bridgeProvider &&
        nextBridgeSyncProblem == bridgeSyncProblem &&
        nextBridgeSyncReason == bridgeSyncReason &&
        nextHasAnnouncement == hasAnnouncement &&
        nextJointChannelId == jointChannelId &&
        nextJointRole == jointRole &&
        nextJointPeerServerId == jointPeerServerId &&
        nextJointPeerServerName == jointPeerServerName &&
        nextJointPeerServerSlug == jointPeerServerSlug &&
        nextJointPeerStatus == jointPeerStatus &&
        nextJointServers == jointServers &&
        nextActiveJointServerIds == activeJointServerIds &&
        nextJointBillingLocked == jointBillingLocked &&
        nextJointOverLimitGraceEndsAt == jointOverLimitGraceEndsAt &&
        nextExternalFreezeAt == externalFreezeAt &&
        nextLoungeAgentId == loungeAgentId &&
        nextMemberCount == memberCount &&
        nextJoined == joined
    ) {
        return this
    }
    return copy(
        name = nextName,
        subtitle = nextSubtitle,
        channelType = nextType,
        kind = nextKind,
        guestVisible = nextGuestVisible,
        archived = nextArchived,
        hasExternalRelation = nextHasExternalRelation,
        bridgeProvider = nextBridgeProvider,
        bridgeSyncProblem = nextBridgeSyncProblem,
        bridgeSyncReason = nextBridgeSyncReason,
        hasAnnouncement = nextHasAnnouncement,
        jointChannelId = nextJointChannelId,
        jointRole = nextJointRole,
        jointPeerServerId = nextJointPeerServerId,
        jointPeerServerName = nextJointPeerServerName,
        jointPeerServerSlug = nextJointPeerServerSlug,
        jointPeerStatus = nextJointPeerStatus,
        jointServers = nextJointServers,
        activeJointServerIds = nextActiveJointServerIds,
        jointBillingLocked = nextJointBillingLocked,
        jointOverLimitGraceEndsAt = nextJointOverLimitGraceEndsAt,
        externalFreezeAt = nextExternalFreezeAt,
        loungeAgentId = nextLoungeAgentId,
        memberCount = nextMemberCount,
        joined = nextJoined,
    )
}

private fun HomeChannelRow.withPendingChannelPatchOverlay(pending: ChannelPendingPatchOverlay): HomeChannelRow {
    val pendingName = pending.name
    val nextName =
        when {
            pendingName == null -> name
            name.trim().removePrefix("#").trim() == pendingName -> name
            else -> pendingName
        }
    val nextSubtitle =
        if (pending.updateDescription) {
            if (subtitle?.trim()?.takeIf { it.isNotEmpty() } == pending.description) subtitle else pending.description
        } else {
            subtitle
        }
    val nextType = pending.channelType ?: channelType
    val nextKind =
        when (pending.channelType) {
            "joint" -> ConversationKind.Joint
            "channel",
            "private" -> ConversationKind.Channel
            else -> kind
        }
    val nextGuestVisible = pending.expectedVisitorVisibleFor(nextName) ?: guestVisible
    val nextArchived = pending.archived ?: archived
    val nextHasAnnouncement = pending.hasAnnouncement ?: hasAnnouncement
    val nextJoined = pending.joined ?: joined
    if (
        nextName == name &&
        nextSubtitle == subtitle &&
        nextType == channelType &&
        nextKind == kind &&
        nextGuestVisible == guestVisible &&
        nextArchived == archived &&
        nextHasAnnouncement == hasAnnouncement &&
        nextJoined == joined
    ) {
        return this
    }
    return copy(
        name = nextName,
        subtitle = nextSubtitle,
        channelType = nextType,
        kind = nextKind,
        guestVisible = nextGuestVisible,
        archived = nextArchived,
        hasAnnouncement = nextHasAnnouncement,
        joined = nextJoined,
    )
}

private fun HomeChannelRow.withChannelMetadataPatch(
    name: String? = null,
    description: String? = null,
    updateDescription: Boolean = false,
    channelType: String? = null,
    guestVisible: Boolean? = null,
): HomeChannelRow {
    val cleanName = name?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
    val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
    val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
    val nextName = cleanName ?: this.name
    val nextSubtitle = if (updateDescription) cleanDescription else subtitle
    val nextType = cleanType ?: this.channelType
    val nextKind =
        when (cleanType) {
            "joint" -> ConversationKind.Joint
            "channel",
            "private" -> ConversationKind.Channel
            else -> kind
        }
    val nextGuestVisible =
        when {
            guestVisible != null -> guestVisible
            cleanType == "private" && !channelSettingsIsAllChannel(this) -> false
            else -> this.guestVisible
        }
    return if (
        nextName == this.name &&
        nextSubtitle == subtitle &&
        nextType == this.channelType &&
        nextKind == kind &&
        nextGuestVisible == this.guestVisible
    ) {
        this
    } else {
        copy(
            name = nextName,
            subtitle = nextSubtitle,
            channelType = nextType,
            kind = nextKind,
            guestVisible = nextGuestVisible,
        )
    }
}

/** The header's stored channel detail after a confirmed settings change (the fields that change shows). */
private fun build.raft.app.model.ConversationSummary.withConfirmedSettings(
    action: ChannelSettingsAction,
    channel: HomeChannelRow,
): build.raft.app.model.ConversationSummary =
    when (action) {
        ChannelSettingsAction.Mute -> copy(activityNotificationPreference = channel.activityNotificationPreference)
        ChannelSettingsAction.Profile -> copy(name = channel.name, subtitle = channel.subtitle)
        ChannelSettingsAction.Visibility -> copy(channelType = channel.channelType, guestVisible = channel.guestVisible)
        ChannelSettingsAction.VisitorVisible -> copy(guestVisible = channel.guestVisible)
        ChannelSettingsAction.Archive -> copy(archived = true)
        ChannelSettingsAction.Unarchive -> copy(archived = false)
        ChannelSettingsAction.Pin,
        ChannelSettingsAction.Delete,
        ChannelSettingsAction.Disconnect,
        ChannelSettingsAction.Leave -> this
    }
