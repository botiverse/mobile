package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.MemberKindWireContract
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.strictMemberKindOrNull
import build.raft.app.toRaftJsonString
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val channelRepositoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private suspend fun RaftNetworkClient.channels(
    priority: DataRequestPriority,
    serverId: ServerId? = null,
    includeArchived: Boolean = false,
): HomeNetworkResponse =
    if (includeArchived) {
        request(priority, "channels", query = CHANNELS_INCLUDING_ARCHIVED_QUERY, serverIdOverride = serverId)
    } else {
        request(priority, "channels", serverIdOverride = serverId)
    }

/**
 * `GET /channels?archived=include` (slock routes/channels.ts; the default is `exclude`): the
 * composer's `#` list offers archived channels, as the web's does. Global search finds them through
 * core's search (`GET /api/search?app=channels`), not this list.
 */
@RaftCoreInternalApi val CHANNELS_INCLUDING_ARCHIVED_QUERY: List<Pair<String, String>> = listOf("archived" to "include")

/** `GET /channels/dm?include=lounges` (`#proj-chat:#44`): returns `{ dms, lounges }` on new servers, bare array on old servers. */
@RaftCoreInternalApi val DIRECT_MESSAGES_INCLUDE_LOUNGES_QUERY: List<Pair<String, String>> = listOf("include" to "lounges")

private suspend fun RaftNetworkClient.directMessages(
    priority: DataRequestPriority,
    serverId: ServerId? = null
): HomeNetworkResponse =
    request(priority, "channels/dm", serverIdOverride = serverId)

private suspend fun RaftNetworkClient.channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse =
    requestWithHeaders(
        priority = priority,
        path = "channels/unread",
        headers = currentInboxFetchReasonHeaders() + RaftStaleMaxAgeRequestHeaders,
        query = CHANNEL_UNREAD_SUMMARY_QUERY,
    )

private suspend fun RaftNetworkClient.serverUnreadSummary(priority: DataRequestPriority): HomeNetworkResponse =
    requestWithHeaders(
        priority = priority,
        path = "servers/unread-summary",
        headers = RaftStaleMaxAgeRequestHeaders,
    )

private suspend fun RaftNetworkClient.createChannel(priority: DataRequestPriority, bodyText: String): HomeNetworkResponse =
    request(priority, "channels", method = "POST", bodyText = bodyText)

private suspend fun RaftNetworkClient.joinChannel(priority: DataRequestPriority, channelId: ChannelId): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/join", method = "POST")

private suspend fun RaftNetworkClient.leaveChannel(priority: DataRequestPriority, channelId: ChannelId): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/leave", method = "POST")

private suspend fun RaftNetworkClient.archiveChannel(priority: DataRequestPriority, channelId: ChannelId): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/archive", method = "POST")

private suspend fun RaftNetworkClient.deleteChannel(priority: DataRequestPriority, channelId: ChannelId): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}", method = "DELETE")

@RaftCoreInternalApi suspend fun RaftNetworkClient.updateChannel(
    priority: DataRequestPriority,
    channelId: ChannelId,
    visibility: ChannelVisibility
): HomeNetworkResponse =
    request(
        priority,
        "channels/${channelId.value}",
        method = "PATCH",
        bodyText = buildJsonObject { put("visibility", visibility.wireValue) }.toRaftJsonString()
    )

private suspend fun RaftNetworkClient.updateChannelProfile(
    priority: DataRequestPriority,
    request: ChannelProfileUpdateRequest
): HomeNetworkResponse =
    request(
        priority,
        "channels/${request.channelId.value}",
        method = "PATCH",
        bodyText = buildChannelProfileUpdateBody(request)
    )

private suspend fun RaftNetworkClient.unarchiveChannel(priority: DataRequestPriority, channelId: ChannelId): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/unarchive", method = "POST")

private suspend fun RaftNetworkClient.setChannelVisitorVisible(
    priority: DataRequestPriority,
    channelId: ChannelId,
    bodyText: String,
): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}", method = "PATCH", bodyText = bodyText)

private suspend fun RaftNetworkClient.openDirectMessage(
    priority: DataRequestPriority,
    bodyText: String,
    serverId: ServerId? = null,
): HomeNetworkResponse =
    request(priority, "channels/dm", method = "POST", bodyText = bodyText, serverIdOverride = serverId)

private suspend fun RaftNetworkClient.setChannelActivityMuted(
    priority: DataRequestPriority,
    channelId: ChannelId,
    bodyText: String
): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/notification-settings", method = "PATCH", bodyText = bodyText)

class RealChannelRepository @RaftCoreInternalApi constructor(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val warningLogger: (String) -> Unit = {},
    private val channelAuthorityStore: SharedChannelAuthorityStore?,
    private val channelEntityStore: SharedChannelEntityStore? = null,
    private val routeServerIdProvider: (() -> String?)? = null,
) : ChannelRepository {
    @OptIn(RaftCoreInternalApi::class)
    constructor(
        sessionStore: RaftAuthSessionStore,
        networkClient: RaftNetworkClient,
        warningLogger: (String) -> Unit = {},
    ) : this(
        sessionStore = sessionStore,
        networkClient = networkClient,
        warningLogger = warningLogger,
        channelAuthorityStore = null,
        channelEntityStore = null,
        routeServerIdProvider = null,
    )
    private fun resolveChannelAuthorityStore(): SharedChannelAuthorityStore? =
        channelAuthorityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelAuthorityStore

    private fun resolveChannelEntityStore(): SharedChannelEntityStore? =
        channelEntityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelEntityStore

    private suspend fun resolvedMutationServerId(fallbackContext: SharedChannelServerContext? = null): ServerId? =
        routeServerIdProvider?.invoke()?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
            ?: fallbackContext?.server?.id
            ?: sessionStore.readSession()?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)

    private val homeDataSource =
        SharedHomeDataSource(
            sessionStore = sessionStore,
            api = NetworkRaftHomeApi(networkClient),
            parseHome = { payload, session ->
                parseRaftHome(payload, session, warningLogger)
            },
            diagnosticsLogger = { message -> warningLogger("home_data_source $message") },
            channelAuthorityStore = channelAuthorityStore,
            channelEntityStore = channelEntityStore,
        )

    override suspend fun getHome(serverId: ServerId): DataResult<HomeSnapshot> =
        homeDataSource.loadHome(serverId, DataRequestPriority.Visible)

    override suspend fun getChannels(serverId: ServerId): DataResult<ChannelSnapshot> {
        val context = serverContext(serverId) ?: return authRequired()
        return fetchChannels(context)
    }

    override suspend fun getChannelsIncludingArchived(serverId: ServerId): DataResult<ChannelSnapshot> {
        val context = serverContext(serverId) ?: return authRequired()
        return fetchChannels(context, includeArchived = true)
    }

    override suspend fun getDirectMessages(serverId: ServerId): DataResult<DirectMessageSnapshot> {
        val context = serverContext(serverId) ?: return authRequired()
        return fetchDirectMessages(context)
    }

    override suspend fun openAgentDirectMessage(agentId: MemberId): DataResult<OpenDirectMessageResult> =
        openDirectMessage(
            memberId = agentId,
            expectedPeerKind = MemberKind.Agent,
            bodyText = buildOpenAgentDirectMessageBody(agentId),
            source = "dm_open_agent"
        )

    override suspend fun openAgentDirectMessage(
        serverId: ServerId,
        agentId: MemberId,
    ): DataResult<OpenDirectMessageResult> =
        openDirectMessage(
            memberId = agentId,
            expectedPeerKind = MemberKind.Agent,
            bodyText = buildOpenAgentDirectMessageBody(agentId),
            source = "dm_open_agent",
            serverId = serverId,
        )

    override suspend fun openUserDirectMessage(userId: MemberId): DataResult<OpenDirectMessageResult> =
        openDirectMessage(
            memberId = userId,
            expectedPeerKind = MemberKind.Human,
            bodyText = buildOpenUserDirectMessageBody(userId),
            source = "dm_open_user"
        )

    override suspend fun openUserDirectMessage(
        serverId: ServerId,
        userId: MemberId,
    ): DataResult<OpenDirectMessageResult> =
        openDirectMessage(
            memberId = userId,
            expectedPeerKind = MemberKind.Human,
            bodyText = buildOpenUserDirectMessageBody(userId),
            source = "dm_open_user",
            serverId = serverId,
        )

    override suspend fun createChannel(request: CreateChannelRequest): DataResult<CreateChannelResult> {
        val context = currentContext() ?: return authRequired()
        val name = request.name.trim()
        if (name.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        if (!name.isSubmittableChannelName()) {
            return DataResult.Error(ScreenError(code = "channel_name_invalid", retryable = false))
        }
        val authorityStore = resolveChannelAuthorityStore()
        val targetServerId = resolvedMutationServerId(context) ?: context.server.id
        val authorityToken = authorityStore?.captureRequestToken(targetServerId.value)
        val entityStore = resolveChannelEntityStore()
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.createChannel(DataRequestPriority.Foreground, buildCreateChannelBody(request)) },
            source = "channel_create",
            mapper = { bodyText ->
                val result =
                    parseSharedCreateChannelResult(bodyText)
                        ?: throw IllegalStateException("Create channel response missing channel")
                if (authorityStore != null && authorityToken != null) {
                    parseChannelViewerAuthority(bodyText)?.let { (channelId, authority) ->
                        authorityStore.writeSingleAnswer(authorityToken, channelId, authority)
                    }
                }
                result.channel.toCanonicalChannelEntity(targetServerId)?.let { entity ->
                    entityStore?.ingestConfirmedChannel(targetServerId, entity)
                }
                result.copy(
                    addedAgentMemberIds = request.agentMemberIds.cleanCreateChannelIds(),
                    addedUserMemberIds = request.userMemberIds.cleanCreateChannelIds()
                )
            }
        )
    }

    override suspend fun joinChannel(channelId: ChannelId): DataResult<ChannelJoinResult> {
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId(context)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.joinChannel(DataRequestPriority.Foreground, channelId) },
            source = "channel_join",
            mapper = { bodyText ->
                val result =
                    parseSharedChannelJoinResult(bodyText, channelId)
                        ?: throw IllegalStateException("Join channel response missing ok")
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.applyPatch(
                        serverId = targetServerId,
                        channelId = channelId,
                        patch = ChannelEntityPatch(joined = true),
                    )
                }
                result
            }
        )
    }

    override suspend fun leaveChannel(channelId: ChannelId): DataResult<ChannelLeaveResult> {
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId(context)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.leaveChannel(DataRequestPriority.Foreground, channelId) },
            source = "channel_leave",
            mapper = { bodyText ->
                val result =
                    parseSharedChannelLeaveResult(bodyText, channelId)
                        ?: throw IllegalStateException("Leave channel response missing ok")
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.applyPatch(
                        serverId = targetServerId,
                        channelId = channelId,
                        patch = ChannelEntityPatch(joined = false),
                    )
                }
                result
            }
        )
    }

    override suspend fun archiveChannel(channelId: ChannelId): DataResult<ChannelArchiveResult> {
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId(context)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.archiveChannel(DataRequestPriority.Foreground, channelId) },
            source = "channel_archive",
            mapper = { bodyText ->
                val result =
                    parseSharedChannelArchiveResult(bodyText, channelId)
                        ?: throw IllegalStateException("Archive channel response missing channel")
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.applyPatch(
                        serverId = targetServerId,
                        channelId = channelId,
                        patch = ChannelEntityPatch(archived = true),
                    )
                }
                result
            }
        )
    }

    /** `POST channels/:id/unarchive`; the server answers with the updated channel row. */
    override suspend fun unarchiveChannel(channelId: ChannelId): DataResult<HomeChannelRow> {
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId(context)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.unarchiveChannel(DataRequestPriority.Foreground, channelId) },
            source = "channel_unarchive",
            mapper = { bodyText ->
                val row =
                    parseSharedChannelRowResult(bodyText)
                        ?.takeIf { it.channelId == channelId }
                        ?: throw IllegalStateException("Unarchive channel response missing channel")
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.applyPatch(
                        serverId = targetServerId,
                        channelId = channelId,
                        patch =
                            ChannelEntityPatch(
                                name = row.name,
                                description = row.subtitle,
                                updateDescription = true,
                                channelType = row.channelType,
                                visitorVisible = row.guestVisible,
                                archived = false,
                            ),
                    )
                }
                row
            }
        )
    }

    /** `PATCH channels/:id` with `{ visitorVisible }`; the server answers with the updated channel row. */
    suspend fun setChannelVisitorVisible(
        channelId: ChannelId,
        visitorVisible: Boolean,
    ): DataResult<HomeChannelRow> {
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId(context)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = {
                networkClient.setChannelVisitorVisible(
                    DataRequestPriority.Foreground,
                    channelId,
                    buildChannelVisitorVisibleBody(visitorVisible),
                )
            },
            source = "channel_visitor_visible",
            mapper = { bodyText ->
                val row =
                    parseSharedChannelRowResult(bodyText)
                        ?.takeIf { it.channelId == channelId }
                        ?: throw IllegalStateException("Visitor visible update response missing channel")
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.applyPatch(
                        serverId = targetServerId,
                        channelId = channelId,
                        patch =
                            ChannelEntityPatch(
                                channelType = row.channelType,
                                visitorVisible = row.guestVisible,
                            ),
                    )
                }
                row
            }
        )
    }

    override suspend fun deleteChannel(channelId: ChannelId): DataResult<ChannelDeleteResult> {
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId(context)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.deleteChannel(DataRequestPriority.Foreground, channelId) },
            source = "channel_delete",
            mapper = { bodyText ->
                val result =
                    parseSharedChannelDeleteResult(bodyText, channelId)
                        ?: throw IllegalStateException("Delete channel response missing ok")
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.removeChannel(targetServerId, channelId)
                }
                result
            }
        )
    }

    override suspend fun updateChannel(channelId: ChannelId, visibility: ChannelVisibility): DataResult<ChannelUpdateResult> {
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        val targetServerId = resolvedMutationServerId()
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.updateChannel(DataRequestPriority.Foreground, channelId, visibility) },
            source = "channel_update_visibility",
            mapper = { bodyText ->
                val row = parseSharedChannelRowResult(bodyText)?.takeIf { it.channelId == channelId }
                val fallbackType = if (visibility == ChannelVisibility.Private) "private" else "channel"
                val result =
                    ChannelUpdateResult(
                        channelId = channelId,
                        channelType = row?.channelType ?: fallbackType,
                        guestVisible = row?.guestVisible,
                    )
                if (targetServerId != null) {
                    resolveChannelEntityStore()?.applyPatch(
                        serverId = targetServerId,
                        channelId = channelId,
                        patch =
                            ChannelEntityPatch(
                                channelType = result.channelType,
                                visitorVisible = result.guestVisible,
                            ),
                    )
                }
                result
            }
        )
    }

    override suspend fun updateChannelProfile(
        request: ChannelProfileUpdateRequest
    ): DataResult<ChannelProfileUpdateResult> {
        val context = currentContext() ?: return authRequired()
        val channelId = request.channelId
        val name = request.name.trim()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        if (!name.isSubmittableChannelName()) {
            return DataResult.Error(ScreenError(code = "channel_name_invalid", retryable = false))
        }
        val canonicalRequest = request.copy(name = name, description = request.description.trim())
        if (canonicalRequest.description.length > 500) {
            return DataResult.Error(ScreenError(code = "channel_description_too_long", retryable = false))
        }
        val targetServerId = resolvedMutationServerId(context)
        val result = executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = {
                networkClient.updateChannelProfile(
                    DataRequestPriority.Foreground,
                    canonicalRequest
                )
            },
            source = "channel_update_profile",
            mapper = { bodyText ->
                parseSharedChannelProfileUpdateResult(bodyText)
                    ?: throw IllegalStateException("Update channel response missing channel")
            }
        )
        val content = result as? DataResult.Content<ChannelProfileUpdateResult> ?: return result
        if (content.data.channelId != channelId) {
            warningLogger(
                "channel_update_profile_identity_mismatch requested=${channelId.value} " +
                    "response=${content.data.channelId.value}"
            )
            return DataResult.Error(
                ScreenError(code = "channel_update_identity_mismatch", retryable = false)
            )
        }
        if (targetServerId != null) {
            resolveChannelEntityStore()?.applyPatch(
                serverId = targetServerId,
                channelId = channelId,
                patch =
                    ChannelEntityPatch(
                        name = content.data.name,
                        description = content.data.description,
                        updateDescription = true,
                    ),
            )
        }
        return content
    }

    override suspend fun setChannelActivityMuted(
        channelId: ChannelId,
        muted: Boolean
    ): DataResult<ChannelActivityMuteSettings> {
        currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = {
                networkClient.setChannelActivityMuted(
                    DataRequestPriority.Foreground,
                    channelId,
                    buildChannelActivityMuteBody(muted)
                )
            },
            source = "channel_activity_mute",
            mapper = { bodyText ->
                channelRepositoryJson
                    .decodeFromString(ChannelActivityMuteSettingsResponse.serializer(), bodyText)
                    .toSettings(channelId)
            }
        )
    }

    private suspend fun fetchChannels(
        context: SharedChannelServerContext,
        includeArchived: Boolean = false,
    ): DataResult<ChannelSnapshot> {
        val authorityStore = resolveChannelAuthorityStore()
        val authorityToken = authorityStore?.captureRequestToken(context.server.id.value)
        val entityStore = resolveChannelEntityStore()
        val entityToken = entityStore?.beginRequest(context.server.id.value)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.channels(DataRequestPriority.Visible, context.server.id, includeArchived) },
            emptyWhen = { it.channels.isEmpty() },
            source = "home_channels",
            mapper = { bodyText ->
                val parsed =
                    parseSharedChannelSnapshot(bodyText, context.server, includeArchived)
                        ?: throw IllegalStateException("Channels response missing channel array")
                if (authorityStore != null && authorityToken != null) {
                    authorityStore.writeAnswers(authorityToken, parseChannelViewerAuthorityList(bodyText))
                }
                val deduped = parsed.channels.dedupeChannelRows()
                if (entityStore != null && entityToken != null) {
                    entityStore.ingestServerChannels(
                        token = entityToken,
                        entities = deduped.mapNotNull { it.toCanonicalChannelEntity(context.server.id) },
                    )
                }
                parsed.copy(channels = deduped)
            }
        )
    }

    private suspend fun fetchDirectMessages(context: SharedChannelServerContext): DataResult<DirectMessageSnapshot> =
        executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.directMessages(DataRequestPriority.Visible, context.server.id) },
            emptyWhen = { it.directMessages.isEmpty() },
            source = "home_direct_messages",
            mapper = { bodyText ->
                val parsed =
                    parseSharedDirectMessageSnapshot(bodyText, context.server, warningLogger)
                        ?: throw IllegalStateException("Direct messages response missing dm array")
                parsed.copy(directMessages = parsed.directMessages.dedupeDirectMessageRows())
            }
        )

    private suspend fun openDirectMessage(
        memberId: MemberId,
        expectedPeerKind: MemberKind,
        bodyText: String,
        source: String,
        serverId: ServerId? = null,
    ): DataResult<OpenDirectMessageResult> {
        val context = if (serverId != null) serverContext(serverId) else currentContext()
        context ?: return authRequired()
        if (memberId.value.isBlank()) return DataResult.Empty(EmptyReason.NoChannels)
        return executeChannel(
            emptyReason = EmptyReason.NoChannels,
            block = { networkClient.openDirectMessage(DataRequestPriority.Foreground, bodyText, context.server.id) },
            source = source,
            mapper = { responseBody ->
                val result =
                    parseSharedOpenDirectMessageResult(responseBody)
                        ?: throw IllegalStateException("Open DM response missing channel")
                val requestedPeerId = memberId.value.trim()
                val actualPeerId = result.conversation.presenceMemberId?.value?.trim()
                val actualPeerKind =
                    result.conversation.directMessagePeerType.strictMemberKindOrNull(
                        source = source,
                        diagnostics = warningLogger,
                        contract = MemberKindWireContract.InternalActor
                    )
                val channelId = result.conversation.channelId.value.trim()
                if (
                    channelId.isBlank() ||
                    actualPeerId != requestedPeerId ||
                    actualPeerKind != expectedPeerKind
                ) {
                    warningLogger(
                        "dm_open_identity_mismatch source=$source " +
                            "requestedPeerId=$requestedPeerId requestedPeerKind=${expectedPeerKind.name} " +
                            "actualPeerId=${actualPeerId ?: "none"} actualPeerKind=${actualPeerKind?.name ?: "none"} " +
                            "channelId=${channelId.ifBlank { "none" }}"
                    )
                    throw IllegalStateException("Open DM response peer identity mismatch")
                }
                result
            }
        )
    }

    private suspend fun serverContext(serverId: ServerId): SharedChannelServerContext? =
        sessionStore.readSession()?.toChannelServerContext(serverId)

    private suspend fun currentContext(): SharedChannelServerContext? {
        val session = sessionStore.readSession() ?: return null
        val selectedId = session.currentServerId ?: return null
        return session.toChannelServerContext(ServerId(selectedId))
    }

    private suspend fun <T> executeChannel(
        emptyReason: EmptyReason,
        block: suspend () -> HomeNetworkResponse,
        emptyWhen: (T) -> Boolean = { false },
        source: String,
        mapper: suspend (String) -> T
    ): DataResult<T> {
        var statusCode: Int? = null
        return try {
            val response = block()
            statusCode = response.code
            // A card dialog's create refused 409 CONFIRMATION_VERSION_MISMATCH: the card as it is now (slock #18929).
            if (!response.isSuccessful) return response.toChannelDataError<T>().withActionCardVersionMismatchOf(response)
            val body = response.bodyText.orEmpty()
            if (body.isBlank()) return DataResult.Empty(emptyReason)
            val result = mapper(body)
            if (emptyWhen(result)) DataResult.Empty(emptyReason) else DataResult.Content(result)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            warningLogger(
                "parse_failed source=$source stage=response_or_mapper status=${statusCode ?: "unknown"} exception=${exception::class.simpleName}"
            )
            DataResult.Error(ScreenError(code = "network_parse_failed", retryable = true))
        }
    }

}

@RaftCoreInternalApi class NetworkRaftHomeApi(
    private val networkClient: RaftNetworkClient
) : RaftHomeApi {
    override suspend fun channels(priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.channels(priority)

    override suspend fun directMessages(priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.request(priority, "channels/dm", query = DIRECT_MESSAGES_INCLUDE_LOUNGES_QUERY)

    override suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.channelUnreadCounts(priority)

    override suspend fun serverUnreadSummary(priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.serverUnreadSummary(priority)

    override suspend fun channels(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.request(priority, "channels", serverIdOverride = serverId)

    override suspend fun directMessages(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.request(
            priority,
            "channels/dm",
            query = DIRECT_MESSAGES_INCLUDE_LOUNGES_QUERY,
            serverIdOverride = serverId,
        )

    override suspend fun channelUnreadCounts(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.requestWithHeaders(
            priority = priority,
            path = "channels/unread",
            headers = currentInboxFetchReasonHeaders() + RaftStaleMaxAgeRequestHeaders,
            query = CHANNEL_UNREAD_SUMMARY_QUERY,
            serverIdOverride = serverId
        )

    override suspend fun serverUnreadSummary(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.requestWithHeaders(
            priority = priority,
            path = "servers/unread-summary",
            headers = RaftStaleMaxAgeRequestHeaders,
            serverIdOverride = serverId
        )
}

@Serializable
data class CreateChannelRequestBody(
    val name: String,
    val description: String? = null,
    val visibility: String = "public",
    val agentIds: List<String> = emptyList(),
    val userIds: List<String> = emptyList(),
    val actionCardMessageId: String? = null,
    val actionCardConfirmationVersion: Int? = null,
)

private val createChannelBodyJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private fun buildCreateChannelBody(request: CreateChannelRequest): String =
    createChannelBodyJson.encodeToString(
        CreateChannelRequestBody(
            name = request.name.trim(),
            description = request.description?.trim()?.takeIf { it.isNotBlank() },
            visibility = request.visibility.trim().ifBlank { "public" },
            agentIds = request.agentMemberIds.cleanCreateChannelIds(),
            userIds = request.userMemberIds.cleanCreateChannelIds(),
            actionCardMessageId = request.actionCardMessageId?.trim()?.takeIf { it.isNotEmpty() },
            actionCardConfirmationVersion = request.actionCardConfirmationVersion,
        )
    )

@Serializable
private data class ChannelProfileUpdateRequestBody(
    val name: String,
    val description: String
)

private fun buildChannelProfileUpdateBody(request: ChannelProfileUpdateRequest): String =
    channelRepositoryJson.encodeToString(
        ChannelProfileUpdateRequestBody(
            name = request.name.trim(),
            description = request.description.trim()
        )
    )

@Serializable
data class OpenAgentDirectMessageRequestBody(val agentId: String)

@Serializable
data class OpenUserDirectMessageRequestBody(val userId: String)

@Serializable
private data class ChannelActivityMuteRequestBody(val activityMuted: Boolean)

@Serializable
private data class ChannelVisitorVisibleRequestBody(val visitorVisible: Boolean)

@Serializable
private data class ChannelActivityMuteSettingsResponse(
    val activityMuted: Boolean,
    val muteFromSeq: Long? = null,
    val activityMuteSupported: Boolean = false,
    val prefsVersion: Long? = null
) {
    fun toSettings(channelId: ChannelId): ChannelActivityMuteSettings =
        ChannelActivityMuteSettings(
            channelId = channelId,
            activityNotificationPreference =
                ChannelActivityNotificationPreference(
                    activityMuted = activityMuted,
                    muteFromSeq = muteFromSeq,
                    activityMuteSupported = activityMuteSupported
                ),
            prefsVersion = prefsVersion
        )
}

private fun buildOpenAgentDirectMessageBody(agentId: MemberId): String =
    channelRepositoryJson.encodeToString(OpenAgentDirectMessageRequestBody(agentId.value))

private fun buildOpenUserDirectMessageBody(userId: MemberId): String =
    channelRepositoryJson.encodeToString(OpenUserDirectMessageRequestBody(userId.value))

private fun buildChannelActivityMuteBody(muted: Boolean): String =
    channelRepositoryJson.encodeToString(ChannelActivityMuteRequestBody(muted))

private fun buildChannelVisitorVisibleBody(visitorVisible: Boolean): String =
    channelRepositoryJson.encodeToString(ChannelVisitorVisibleRequestBody(visitorVisible))

@Serializable
private data class ChannelErrorBody(
    val code: String? = null,
    // `archived_name_collision` (409 from `POST channels`): the archived channel holding the name.
    val archivedChannelId: String? = null,
    val archivedChannelName: String? = null,
    val archivedChannelType: String? = null,
    val canUnarchiveArchivedChannel: Boolean? = null
)

private data class SharedChannelServerContext(
    val session: StoredAuthSession,
    val server: ServerSummary
)

private fun StoredAuthSession.toChannelServerContext(serverId: ServerId): SharedChannelServerContext? {
    val requestedId = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
    val server = servers.firstOrNull { it.id == requestedId }?.toServerSummary() ?: return null
    return SharedChannelServerContext(session = this, server = server)
}

private fun authRequired(): DataResult.NoPermission =
    authSessionRequiredResult()

private fun <T> HomeNetworkResponse.toChannelDataError(): DataResult<T> {
    val envelope = parseHttpErrorEnvelope()
    val serverMessage = envelope?.serverMessage
    val serverCode = envelope?.serverCode
    return when (code) {
        401 -> toAuthSessionRequiredResult(envelope)
        403 ->
            if (isNonPermissionPlanOrQuota403Code(serverCode)) {
                DataResult.Error(
                    ScreenError(
                        code = requireNotNull(serverCode),
                        retryable = false,
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        traceId = traceId,
                    )
                )
            } else {
                DataResult.NoPermission(
                    PermissionBlocker(
                        code = channelErrorCode("server_forbidden", envelope),
                        requiredCapability = "server_access",
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        traceId = traceId,
                    )
                )
            }
        in 500..599 ->
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    retryable = true,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    traceId = traceId,
                )
            )
        else ->
            DataResult.Error(
                ScreenError(
                    code = channelErrorCode("http_$code", envelope),
                    retryable = false,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    serverFields = channelErrorServerFields(),
                    traceId = traceId,
                )
            )
    }
}

/**
 * The structured fields of a refusal the caller needs beyond its code: for
 * `archived_name_collision`, the archived channel holding the name (see
 * [archivedNameCollisionOrNull]). Empty for every other refusal.
 */
private fun HomeNetworkResponse.channelErrorServerFields(): Map<String, String> {
    val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() } ?: return emptyMap()
    val body =
        runCatching { channelRepositoryJson.decodeFromString(ChannelErrorBody.serializer(), payload) }.getOrNull()
            ?: return emptyMap()
    if (body.code?.trim() != ARCHIVED_NAME_COLLISION) return emptyMap()
    return buildMap {
        body.archivedChannelId?.trim()?.takeIf(String::isNotBlank)?.let { put(ARCHIVED_CHANNEL_ID_FIELD, it) }
        body.archivedChannelName?.trim()?.takeIf(String::isNotBlank)?.let { put(ARCHIVED_CHANNEL_NAME_FIELD, it) }
        body.archivedChannelType?.trim()?.takeIf(String::isNotBlank)?.let { put(ARCHIVED_CHANNEL_TYPE_FIELD, it) }
        put(CAN_UNARCHIVE_ARCHIVED_CHANNEL_FIELD, (body.canUnarchiveArchivedChannel == true).toString())
    }
}

private fun channelErrorCode(fallback: String, envelope: HttpErrorEnvelope?): String =
    envelope?.serverCode
        ?: envelope?.serverMessage.toChannelValidationErrorCode()
        ?: fallback

private fun String?.toChannelValidationErrorCode(): String? {
    val normalized = this?.trim()?.lowercase().orEmpty()
    return when {
        "channel name must start with a letter" in normalized -> "channel_name_invalid"
        else -> null
    }
}

private fun List<String>.cleanCreateChannelIds(): List<String> =
    mapNotNull { it.trim().takeIf(String::isNotBlank) }.distinct()

private fun List<HomeChannelRow>.dedupeChannelRows(): List<HomeChannelRow> {
    val deduped = LinkedHashMap<String, HomeChannelRow>()
    for (conversation in this) {
        val key = conversation.homeCacheKey
        deduped.remove(key)
        deduped[key] = conversation
    }
    return deduped.values.toList()
}

private fun List<HomeDirectMessageRow>.dedupeDirectMessageRows(): List<HomeDirectMessageRow> {
    val deduped = LinkedHashMap<String, HomeDirectMessageRow>()
    for (conversation in this) {
        val key = conversation.homeCacheKey
        deduped.remove(key)
        deduped[key] = conversation
    }
    return deduped.values.toList()
}

private val HomeConversationRow.homeCacheKey: String
    get() =
        if (kind == ConversationKind.Thread) threadId.value
        else channelId?.value ?: threadId.value
